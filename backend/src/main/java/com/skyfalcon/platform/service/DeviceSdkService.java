package com.skyfalcon.platform.service;

import com.dji.flighthubsdk.FlightHubSDK;
import com.dji.flighthubsdk.bean.AircraftAttitude;
import com.dji.flighthubsdk.bean.AircraftBatteryInfo;
import com.dji.flighthubsdk.bean.AircraftHomeDistance;
import com.dji.flighthubsdk.bean.AircraftLocation;
import com.dji.flighthubsdk.bean.AircraftModeCode;
import com.dji.flighthubsdk.bean.AircraftPayloadGimbalAttitude;
import com.dji.flighthubsdk.bean.AircraftPayloadsGimbalAttitude;
import com.dji.flighthubsdk.bean.AircraftPositionState;
import com.dji.flighthubsdk.bean.AircraftSpeed;
import com.dji.flighthubsdk.bean.Device;
import com.dji.flighthubsdk.bean.DeviceDetailInfo;
import com.dji.flighthubsdk.bean.DeviceTopo;
import com.dji.flighthubsdk.bean.DeviceStatusModel;
import com.dji.flighthubsdk.bean.DeviceTopoChange;
import com.dji.flighthubsdk.bean.DockAlarmState;
import com.dji.flighthubsdk.bean.DockCoverState;
import com.dji.flighthubsdk.bean.DockDroneChargeState;
import com.dji.flighthubsdk.bean.DockJobNumber;
import com.dji.flighthubsdk.bean.DockLocation;
import com.dji.flighthubsdk.bean.DockMeteorologicalInfo;
import com.dji.flighthubsdk.bean.DockModeCode;
import com.dji.flighthubsdk.bean.DockNetworkState;
import com.dji.flighthubsdk.bean.DockPowerState;
import com.dji.flighthubsdk.bean.DockStatusItemResult;
import com.dji.flighthubsdk.bean.DockStatusPropertiesResult;
import com.dji.flighthubsdk.bean.DockStorageState;
import com.dji.flighthubsdk.bean.DroneStatusItemResult;
import com.dji.flighthubsdk.bean.DroneStatusPropertiesResult;
import com.dji.flighthubsdk.bean.FlightHubError;
import com.dji.flighthubsdk.bean.FlightHubSdkConfig;
import com.dji.flighthubsdk.bean.HeaderKeyValue;
import com.dji.flighthubsdk.bean.ModelInfo;
import com.dji.flighthubsdk.bean.SubDeviceInfo;
import com.dji.flighthubsdk.bean.WorkspaceDeviceChange;
import com.dji.flighthubsdk.core.Dock;
import com.dji.flighthubsdk.core.Drone;
import com.dji.flighthubsdk.core.JniLibraryLoader;
import com.dji.flighthubsdk.core.Workspace;
import com.dji.flighthubsdk.generated.FlightHubSdkErrorCode;
import com.skyfalcon.platform.config.SdkProperties;
import com.skyfalcon.platform.model.DashboardOverview;
import com.skyfalcon.platform.model.DeviceCounts;
import com.skyfalcon.platform.model.DeviceDetailView;
import com.skyfalcon.platform.model.DeviceSnapshot;
import com.skyfalcon.platform.model.DeviceStatusSnapshot;
import com.skyfalcon.platform.model.DeviceTreeNode;
import com.skyfalcon.platform.model.OsdChangePage;
import com.skyfalcon.platform.model.OsdChangeView;
import com.skyfalcon.platform.model.OsdFieldView;
import com.skyfalcon.platform.model.OsdSnapshotView;
import com.skyfalcon.platform.model.SubDeviceView;
import jakarta.annotation.PostConstruct;
import jakarta.annotation.PreDestroy;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Clock;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.Deque;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.NoSuchElementException;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.Executors;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicLong;
import java.util.concurrent.atomic.AtomicReference;
import java.util.function.IntConsumer;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Service;

/**
 * 通过 DJI FlightHub Cloud API 2 SDK 维护工作空间内机场、飞机的实时快照。
 *
 * <p>SDK 回调只提供在线状态与位置，不提供"最后一次已知位置"的历史接口，因此离线且从未
 * 上报过位置的设备不会出现在地图上，前端会明确标注为"位置未知"。
 *
 * <p>除基础在线/位置外，本服务还缓存 OSD 遥测字段与字段变更记录，并通过 SSE 主动推送，
 * 供设备管理页与 SEI/OSD 页共用。
 */
@Service
public class DeviceSdkService {

    private static final Logger log = LoggerFactory.getLogger(DeviceSdkService.class);

    private static final String CLASS_DRONE = "drone";
    private static final Set<String> DOCK_CLASSES = Set.of("airport", "dock");
    private static final int MAX_CHANGES_PER_DEVICE = 400;
    private static final long DETAIL_CACHE_MS = 60_000L;

    private final SdkProperties properties;
    private final Clock clock;
    private final DeviceEventStream eventStream;
    private final ScheduledExecutorService scheduler;
    private final Map<String, DeviceState> devices = new ConcurrentHashMap<>();
    private final AtomicBoolean stopped = new AtomicBoolean();
    private final AtomicBoolean jniLoaded = new AtomicBoolean();
    private final AtomicBoolean refreshRunning = new AtomicBoolean();
    private final AtomicLong changeSeq = new AtomicLong();

    private volatile boolean sdkReady;
    private volatile String sdkError;
    private volatile String sdkVersion;
    private volatile long lastSyncAt;
    private volatile long nextInitAttemptAt;

    private volatile int workspaceChangeListenId = -1;
    private volatile int topoChangeListenId = -1;

    public DeviceSdkService(SdkProperties properties, Clock clock, DeviceEventStream eventStream) {
        this.properties = properties;
        this.clock = clock;
        this.eventStream = eventStream;
        this.scheduler = Executors.newSingleThreadScheduledExecutor(runnable -> {
            Thread thread = new Thread(runnable, "flighthub-sdk-sync");
            thread.setDaemon(true);
            return thread;
        });
    }

    @PostConstruct
    void start() {
        if (!properties.isEnabled()) {
            log.info("FlightHub SDK 接入已关闭（skyfalcon.sdk.enabled=false）");
            return;
        }
        long interval = Math.max(2_000L, properties.getRefreshIntervalMs());
        scheduler.scheduleWithFixedDelay(this::refreshSafely, 500L, interval, TimeUnit.MILLISECONDS);
        log.info("FlightHub SDK 同步任务已启动，目标 {}:{}，间隔 {}ms",
                properties.getAddress(), properties.getPort(), interval);
    }

    @PreDestroy
    void stop() {
        if (!stopped.compareAndSet(false, true)) {
            return;
        }
        scheduler.shutdownNow();
        cancelGlobalListeners();
        for (DeviceState state : new ArrayList<>(devices.values())) {
            cancelListeners(state);
        }
        devices.clear();
        sdkReady = false;
        // 不调用 FlightHubSDK.shutdown()：在 SDK 网络线程仍有请求时做原生释放会触发 JNI 段错误。
        // 本服务是独立进程，JVM 退出时由操作系统回收原生资源。
        log.info("FlightHub SDK 同步任务已停止");
    }

    // ------------------------------------------------------------------
    // 对外只读接口
    // ------------------------------------------------------------------

    /** 供 HTTP 接口读取的内存快照，不阻塞请求线程。 */
    public DashboardOverview overview() {
        Map<String, String> nameBySn = new HashMap<>();
        for (DeviceState state : devices.values()) {
            nameBySn.put(state.sn, state.displayName());
        }

        List<DeviceSnapshot> snapshots = new ArrayList<>(devices.size());
        int airportOnline = 0;
        int airportOffline = 0;
        int aircraftOnline = 0;
        int aircraftOffline = 0;

        for (DeviceState state : devices.values()) {
            snapshots.add(state.toSnapshot(nameBySn));
            if (state.isDock()) {
                if (state.online) {
                    airportOnline++;
                } else {
                    airportOffline++;
                }
            } else {
                if (state.online) {
                    aircraftOnline++;
                } else {
                    aircraftOffline++;
                }
            }
        }

        sortSnapshots(snapshots);
        return new DashboardOverview(
                status(),
                sdkVersion,
                sdkError,
                lastSyncAt,
                clock.millis(),
                Math.max(1_000L, properties.getRefreshIntervalMs()),
                DeviceCounts.of(airportOnline, airportOffline),
                DeviceCounts.of(aircraftOnline, aircraftOffline),
                List.copyOf(snapshots));
    }

    public List<DeviceSnapshot> snapshots() {
        Map<String, String> nameBySn = new HashMap<>();
        for (DeviceState state : devices.values()) {
            nameBySn.put(state.sn, state.displayName());
        }
        List<DeviceSnapshot> list = new ArrayList<>(devices.size());
        for (DeviceState state : devices.values()) {
            list.add(state.toSnapshot(nameBySn));
        }
        sortSnapshots(list);
        return list;
    }

    /** 设备拓扑树：机场为根节点，飞机挂到父机场下。 */
    public List<DeviceTreeNode> topology() {
        Map<String, DeviceState> bySn = new LinkedHashMap<>(devices);
        List<DeviceState> roots = new ArrayList<>();
        Map<String, List<DeviceState>> children = new HashMap<>();
        for (DeviceState state : bySn.values()) {
            String parent = state.parentSn;
            if (parent != null && bySn.containsKey(parent)) {
                children.computeIfAbsent(parent, key -> new ArrayList<>()).add(state);
            } else {
                roots.add(state);
            }
        }
        Comparator<DeviceState> order = Comparator
                .comparing((DeviceState state) -> !state.isDock())
                .thenComparing(DeviceState::displayName, String.CASE_INSENSITIVE_ORDER);
        roots.sort(order);
        for (List<DeviceState> list : children.values()) {
            list.sort(order);
        }
        List<DeviceTreeNode> nodes = new ArrayList<>(roots.size());
        for (DeviceState root : roots) {
            nodes.add(toNode(root, children, 0));
        }
        return nodes;
    }

    public DeviceDetailView detail(String sn) {
        DeviceState state = devices.get(sn);
        if (state == null) {
            throw new NoSuchElementException("设备不存在: " + sn);
        }
        long now = clock.millis();
        DeviceDetailInfo info = state.rawDetail();
        String detailError = null;
        if (state.detailIsStale(now, DETAIL_CACHE_MS)) {
            FetchResult<DeviceDetailInfo> fetched = fetchDetailInfo(sn);
            if (fetched.value() != null) {
                info = fetched.value();
                state.setDetail(info, now);
            } else {
                detailError = fetched.error();
            }
        }
        return state.toDetail(info, detailError);
    }

    public OsdSnapshotView osd(String sn) {
        DeviceState state = devices.get(sn);
        if (state == null) {
            throw new NoSuchElementException("设备不存在: " + sn);
        }
        return state.osdSnapshot();
    }

    /**
     * 最近一次 OSD 回调中的原始数值。供模拟 SEI 使用：模拟数据需要数值而不是展示字符串，
     * 且不能把格式化后的坐标（6 位小数）再反解成浮点数。
     */
    public RawTelemetry rawTelemetry(String sn) {
        DeviceState state = devices.get(sn);
        return state == null ? null : state.rawTelemetry();
    }

    public OsdChangePage osdChanges(String sn, long since, int limit) {
        DeviceState state = devices.get(sn);
        if (state == null) {
            throw new NoSuchElementException("设备不存在: " + sn);
        }
        return state.changes(since, Math.max(1, Math.min(500, limit)));
    }

    /** 机场状态快照，直接调用 SDK getDockDeviceStatus。 */
    public List<DeviceStatusSnapshot> dockSnapshots() {
        List<String> sns = devices.values().stream()
                .filter(DeviceState::isDock)
                .map(state -> state.sn)
                .toList();
        if (sns.isEmpty()) {
            return List.of();
        }
        Workspace workspace = FlightHubSDK.getWorkspaceInstance();
        if (workspace == null) {
            return List.of();
        }
        CountDownLatch latch = new CountDownLatch(1);
        AtomicReference<List<DockStatusItemResult>> result = new AtomicReference<>();
        AtomicReference<FlightHubError> errorRef = new AtomicReference<>();
        try {
            workspace.getDeviceManageModule().getDockDeviceStatus(sns, (error, items) -> {
                result.set(items);
                errorRef.set(error);
                latch.countDown();
            });
            if (!latch.await(Math.max(1_000L, properties.getDeviceListTimeoutMs()), TimeUnit.MILLISECONDS)) {
                log.warn("获取机场状态快照超时");
                return List.of();
            }
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            return List.of();
        } catch (Throwable t) {
            log.warn("获取机场状态快照异常", t);
            return List.of();
        }
        FlightHubError error = errorRef.get();
        if (error != null && !error.isSuccess()) {
            log.warn("获取机场状态快照失败: {}", describeError(error));
            return List.of();
        }
        List<DockStatusItemResult> items = result.get();
        if (items == null) {
            return List.of();
        }
        List<DeviceStatusSnapshot> snapshots = new ArrayList<>(items.size());
        for (DockStatusItemResult item : items) {
            if (item == null) {
                continue;
            }
            DeviceStatusModel model = item.getDeviceModel();
            snapshots.add(new DeviceStatusSnapshot(
                    item.getSn(),
                    item.isOnline(),
                    item.getUpdatedTime(),
                    model == null ? null : model.getKey(),
                    model == null ? null : model.getName(),
                    dockProperties(item.getProperties())));
        }
        return snapshots;
    }

    /** 飞机状态快照，直接调用 SDK getDroneDeviceStatus。 */
    public List<DeviceStatusSnapshot> droneSnapshots() {
        List<String> sns = devices.values().stream()
                .filter(state -> !state.isDock())
                .map(state -> state.sn)
                .toList();
        if (sns.isEmpty()) {
            return List.of();
        }
        Workspace workspace = FlightHubSDK.getWorkspaceInstance();
        if (workspace == null) {
            return List.of();
        }
        CountDownLatch latch = new CountDownLatch(1);
        AtomicReference<List<DroneStatusItemResult>> result = new AtomicReference<>();
        AtomicReference<FlightHubError> errorRef = new AtomicReference<>();
        try {
            workspace.getDeviceManageModule().getDroneDeviceStatus(sns, (error, items) -> {
                result.set(items);
                errorRef.set(error);
                latch.countDown();
            });
            if (!latch.await(Math.max(1_000L, properties.getDeviceListTimeoutMs()), TimeUnit.MILLISECONDS)) {
                log.warn("获取飞机状态快照超时");
                return List.of();
            }
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            return List.of();
        } catch (Throwable t) {
            log.warn("获取飞机状态快照异常", t);
            return List.of();
        }
        FlightHubError error = errorRef.get();
        if (error != null && !error.isSuccess()) {
            log.warn("获取飞机状态快照失败: {}", describeError(error));
            return List.of();
        }
        List<DroneStatusItemResult> items = result.get();
        if (items == null) {
            return List.of();
        }
        List<DeviceStatusSnapshot> snapshots = new ArrayList<>(items.size());
        for (DroneStatusItemResult item : items) {
            if (item == null) {
                continue;
            }
            DeviceStatusModel model = item.getDeviceModel();
            snapshots.add(new DeviceStatusSnapshot(
                    item.getSn(),
                    item.isOnline(),
                    item.getUpdatedTime(),
                    model == null ? null : model.getKey(),
                    model == null ? null : model.getName(),
                    droneProperties(item.getProperties())));
        }
        return snapshots;
    }

    /** 供任务、媒体、SEI 等模块复用的 SDK 入口。 */
    public Workspace workspace() {
        return sdkReady ? FlightHubSDK.getWorkspaceInstance() : null;
    }

    public Dock dock(String sn) {
        return sdkReady ? FlightHubSDK.getDockInstance(sn) : null;
    }

    public Drone drone(String sn) {
        return sdkReady ? FlightHubSDK.getDroneInstance(sn) : null;
    }

    public Map<String, DeviceSnapshot> snapshotsBySn() {
        Map<String, String> nameBySn = new HashMap<>();
        for (DeviceState state : devices.values()) {
            nameBySn.put(state.sn, state.displayName());
        }
        Map<String, DeviceSnapshot> map = new LinkedHashMap<>();
        for (DeviceState state : devices.values()) {
            map.put(state.sn, state.toSnapshot(nameBySn));
        }
        return map;
    }

    public boolean isReady() {
        return sdkReady;
    }

    public String status() {
        if (!properties.isEnabled()) {
            return "DISABLED";
        }
        if (sdkReady) {
            return "READY";
        }
        return sdkError != null ? "ERROR" : "CONNECTING";
    }

    public String lastError() {
        return sdkError;
    }

    // ------------------------------------------------------------------
    // SDK 初始化与轮询
    // ------------------------------------------------------------------

    private void refreshSafely() {
        if (!refreshRunning.compareAndSet(false, true)) {
            return;
        }
        try {
            refresh();
        } catch (Throwable t) {
            sdkError = "SDK 刷新异常: " + describeThrowable(t);
            log.warn("FlightHub SDK 刷新异常", t);
        } finally {
            refreshRunning.set(false);
        }
    }

    private void refresh() {
        if (stopped.get() || !properties.isEnabled()) {
            return;
        }
        if (!sdkReady) {
            if (clock.millis() < nextInitAttemptAt) {
                return;
            }
            initializeSdk();
            if (!sdkReady) {
                return;
            }
        }

        List<DeviceTopo> topologies = fetchDeviceList();
        if (topologies == null) {
            // 保留上一份真实快照并继续重试，避免重建 SDK 时触发原生库的关闭竞态。
            return;
        }

        reconcile(topologies);
        lastSyncAt = clock.millis();
        sdkError = null;
    }

    private void initializeSdk() {
        if (sdkReady || stopped.get()) {
            return;
        }
        String target = properties.getAddress() + ":" + properties.getPort();
        try {
            if (!jniLoaded.get()) {
                JniLibraryLoader.loadLibrary();
                jniLoaded.set(true);
            }

            // 底座要求同时携带 auth_keys: user_id 与 user_id: <账号> 两个头
            List<HeaderKeyValue> headers = List.of(
                    new HeaderKeyValue("auth_keys", "user_id"),
                    new HeaderKeyValue("user_id", properties.getUserId()));
            FlightHubSDK.setWebSocketAuthHeaders(headers);
            FlightHubSDK.setHttpHeaders(headers);

            FlightHubSdkConfig config = new FlightHubSdkConfig();
            config.setAddress(properties.getAddress());
            config.setPort(properties.getPort());
            config.setNotificationServerAddress(properties.getNotificationServerAddress());
            config.setLogLevel(properties.getLogLevel());
            config.setLogToConsole(properties.isLogToConsole());
            config.setLogFilePath(resolveLogFilePath());
            config.setLogMaxFileSize(5L * 1024L * 1024L);
            config.setLogMaxFiles(3);

            FlightHubSdkErrorCode code = FlightHubSDK.initialize(config);
            if (code != FlightHubSdkErrorCode.SUCCESS) {
                sdkError = "SDK 初始化失败: " + code;
                nextInitAttemptAt = clock.millis() + properties.getInitRetryMs();
                log.warn("FlightHub SDK 初始化失败（{}），{}ms 后重试", code, properties.getInitRetryMs());
                return;
            }

            sdkReady = true;
            sdkError = null;
            sdkVersion = FlightHubSDK.getVersion();
            nextInitAttemptAt = 0L;
            subscribeGlobalListeners();
            log.info("FlightHub SDK 已连接 {}，版本 {}", target, sdkVersion);
        } catch (Throwable t) {
            sdkReady = false;
            sdkError = "SDK 初始化异常: " + describeThrowable(t);
            nextInitAttemptAt = clock.millis() + properties.getInitRetryMs();
            log.warn("FlightHub SDK 初始化异常，{}ms 后重试", properties.getInitRetryMs(), t);
        }
    }

    private String resolveLogFilePath() {
        Path logPath = Path.of(properties.getLogFilePath()).toAbsolutePath().normalize();
        Path parent = logPath.getParent();
        if (parent != null) {
            try {
                Files.createDirectories(parent);
            } catch (IOException e) {
                log.warn("创建 SDK 日志目录失败: {}", parent, e);
            }
        }
        return logPath.toString();
    }

    private void subscribeGlobalListeners() {
        Workspace workspace = FlightHubSDK.getWorkspaceInstance();
        if (workspace == null) {
            return;
        }
        try {
            workspaceChangeListenId = workspace.getDeviceManageModule()
                    .listenWorkspaceDeviceChanged(this::onWorkspaceDeviceChanged);
            topoChangeListenId = workspace.getDeviceManageModule()
                    .listenDeviceTopoChanged(this::onDeviceTopoChanged);
            log.info("已订阅工作空间设备变更与拓扑变更事件");
        } catch (Throwable t) {
            log.warn("订阅设备变更事件失败", t);
        }
    }

    private void cancelGlobalListeners() {
        Workspace workspace = FlightHubSDK.getWorkspaceInstance();
        if (workspace == null) {
            return;
        }
        try {
            if (workspaceChangeListenId >= 0) {
                workspace.getDeviceManageModule().cancelListenWorkspaceDeviceChanged(workspaceChangeListenId);
            }
            if (topoChangeListenId >= 0) {
                workspace.getDeviceManageModule().cancelListenDeviceTopoChanged(topoChangeListenId);
            }
        } catch (Throwable t) {
            log.debug("取消设备变更监听失败", t);
        } finally {
            workspaceChangeListenId = -1;
            topoChangeListenId = -1;
        }
    }

    private void onWorkspaceDeviceChanged(WorkspaceDeviceChange change) {
        if (change == null || change.getDeviceChanges() == null) {
            return;
        }
        List<String> sns = new ArrayList<>();
        for (var item : change.getDeviceChanges()) {
            if (item == null) {
                continue;
            }
            if (item.getChangeDevices() != null) {
                sns.addAll(item.getChangeDevices());
            }
        }
        eventStream.publish("device-change", Map.of(
                "changeType", "workspace-device",
                "devices", sns,
                "at", clock.millis()));
        triggerRefresh();
    }

    private void onDeviceTopoChanged(DeviceTopoChange change) {
        if (change == null) {
            return;
        }
        Map<String, Object> payload = new LinkedHashMap<>();
        payload.put("gatewaySn", change.getGatewaySn());
        payload.put("devices", change.getDevices() == null ? List.of() : change.getDevices());
        payload.put("at", clock.millis());
        eventStream.publish("topo-change", payload);
        triggerRefresh();
    }

    private void triggerRefresh() {
        try {
            scheduler.execute(this::refreshSafely);
        } catch (Throwable t) {
            log.debug("触发设备刷新失败", t);
        }
    }

    private List<DeviceTopo> fetchDeviceList() {
        CountDownLatch latch = new CountDownLatch(1);
        AtomicReference<List<DeviceTopo>> result = new AtomicReference<>();
        AtomicReference<FlightHubError> errorRef = new AtomicReference<>();

        try {
            Workspace workspace = FlightHubSDK.getWorkspaceInstance();
            if (workspace == null) {
                sdkError = "工作空间未就绪";
                return null;
            }
            workspace.getDeviceManageModule().getDeviceList((topologies, error) -> {
                result.set(topologies);
                errorRef.set(error);
                latch.countDown();
            });

            long timeout = Math.max(1_000L, properties.getDeviceListTimeoutMs());
            if (!latch.await(timeout, TimeUnit.MILLISECONDS)) {
                sdkError = "获取设备列表超时（" + timeout + "ms）";
                log.warn("获取设备列表超时");
                return null;
            }
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            sdkError = "获取设备列表被中断";
            return null;
        } catch (Throwable t) {
            sdkError = "获取设备列表异常: " + describeThrowable(t);
            log.warn("获取设备列表异常", t);
            return null;
        }

        FlightHubError error = errorRef.get();
        if (error != null && !error.isSuccess()) {
            sdkError = "获取设备列表失败: " + describeError(error);
            log.warn("获取设备列表失败: {}", error);
            return null;
        }

        List<DeviceTopo> topologies = result.get();
        return topologies != null ? topologies : List.of();
    }

    private FetchResult<DeviceDetailInfo> fetchDetailInfo(String sn) {
        Workspace workspace = FlightHubSDK.getWorkspaceInstance();
        if (workspace == null) {
            return new FetchResult<>(null, "工作空间未就绪");
        }
        CountDownLatch latch = new CountDownLatch(1);
        AtomicReference<DeviceDetailInfo> result = new AtomicReference<>();
        AtomicReference<FlightHubError> errorRef = new AtomicReference<>();
        try {
            workspace.getDeviceManageModule().getDeviceDetailInfo(sn, (error, detail) -> {
                result.set(detail);
                errorRef.set(error);
                latch.countDown();
            });
            if (!latch.await(Math.max(1_000L, properties.getDeviceListTimeoutMs()), TimeUnit.MILLISECONDS)) {
                return new FetchResult<>(null, "获取设备详情超时");
            }
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            return new FetchResult<>(null, "获取设备详情被中断");
        } catch (Throwable t) {
            return new FetchResult<>(null, "获取设备详情异常: " + describeThrowable(t));
        }
        FlightHubError error = errorRef.get();
        if (error != null && !error.isSuccess()) {
            return new FetchResult<>(null, "获取设备详情失败: " + describeError(error));
        }
        return new FetchResult<>(result.get(), null);
    }

    private void reconcile(List<DeviceTopo> topologies) {
        Set<String> present = new HashSet<>();
        for (DeviceTopo topology : topologies) {
            if (topology == null) {
                continue;
            }
            Device main = topology.getDevice();
            String mainSn = main == null ? null : main.getDeviceSn();
            if (main != null) {
                applyDevice(main, null, present);
            }
            if (topology.getSubDevices() != null) {
                for (Device sub : topology.getSubDevices()) {
                    if (sub != null) {
                        applyDevice(sub, mainSn, present);
                    }
                }
            }
        }

        for (String sn : new ArrayList<>(devices.keySet())) {
            if (!present.contains(sn)) {
                DeviceState removed = devices.remove(sn);
                if (removed != null) {
                    cancelListeners(removed);
                    log.info("设备已从工作空间移除 sn={}", sn);
                    eventStream.publish("device", Map.of(
                            "sn", sn,
                            "removed", true,
                            "at", clock.millis()));
                }
            }
        }
    }

    private void applyDevice(Device device, String topologyParentSn, Set<String> present) {
        String deviceClass = device.getDeviceClass();
        if (!isDockClass(deviceClass) && !CLASS_DRONE.equals(deviceClass)) {
            return;
        }
        String sn = device.getDeviceSn();
        if (sn == null || sn.isBlank()) {
            return;
        }

        present.add(sn);
        boolean created = !devices.containsKey(sn);
        DeviceState state = devices.computeIfAbsent(sn, DeviceState::new);

        String parentSn = topologyParentSn;
        List<String> parentSns = device.getParentSns();
        if ((parentSn == null || parentSn.isBlank()) && parentSns != null && !parentSns.isEmpty()) {
            parentSn = parentSns.get(0);
        }

        state.updateMetadata(device, parentSn);
        state.applyOnline(device.isOnline(), clock.millis(), this);
        ensureSubscribed(state);
        if (created) {
            eventStream.publish("device", Map.of(
                    "sn", sn,
                    "name", state.displayName(),
                    "deviceClass", state.deviceClass,
                    "online", state.online,
                    "at", clock.millis()));
        }
    }

    // ------------------------------------------------------------------
    // OSD 订阅
    // ------------------------------------------------------------------

    private void ensureSubscribed(DeviceState state) {
        if (!sdkReady || !state.beginSubscriptionAttempt()) {
            return;
        }
        try {
            if (state.isDock()) {
                Dock dock = FlightHubSDK.getDockInstance(state.sn);
                if (dock == null) {
                    state.cancelAll();
                    return;
                }
                subscribeDock(state, dock);
            } else {
                Drone drone = FlightHubSDK.getDroneInstance(state.sn);
                if (drone == null) {
                    state.cancelAll();
                    return;
                }
                subscribeDrone(state, drone);
            }
            log.info("已订阅设备实时状态 sn={} class={} 字段数={}",
                    state.sn, state.deviceClass, state.listenCount());
        } catch (Throwable t) {
            log.warn("订阅设备实时状态失败 sn={}，稍后重试", state.sn, t);
            cancelListeners(state);
        }
    }

    private void subscribeDock(DeviceState state, Dock dock) {
        state.subscribe(dock.getDeviceStateModule().listenDockOnlineStatus(status -> {
            if (status != null) {
                state.applyOnline(status.isOnline(), clock.millis(), this);
            }
        }), dock.getDeviceStateModule()::cancelListenDockOnlineStatus);

        state.subscribe(dock.getDockOsdModule().listenDockLocation((DockLocation location) -> {
            if (location == null) {
                return;
            }
            state.updateLocation(location.getLatitude(), location.getLongitude(),
                    location.getHeight(), clock.millis());
            recordOsd(state, "latitude", "纬度", fmtCoord(location.getLatitude()), "°", "dock-osd");
            recordOsd(state, "longitude", "经度", fmtCoord(location.getLongitude()), "°", "dock-osd");
            recordOsd(state, "height", "机场海拔", fmt(location.getHeight()), "m", "dock-osd");
            recordOsd(state, "heading", "机场朝向", fmt(location.getHeading()), "°", "dock-osd");
        }), dock.getDockOsdModule()::cancelListenDockLocation);

        state.subscribe(dock.getDockOsdModule().listenDockCoverState((DockCoverState value) -> {
            if (value != null) {
                recordOsd(state, "coverState", "舱盖状态",
                        switch (value.getCoverState()) {
                            case 0 -> "关闭";
                            case 1 -> "打开";
                            default -> "未知(" + value.getCoverState() + ")";
                        }, "", "dock-osd");
            }
        }), dock.getDockOsdModule()::cancelListenDockCoverState);

        state.subscribe(dock.getDockOsdModule().listenDockJobNumber((DockJobNumber value) -> {
            if (value != null) {
                recordOsd(state, "jobNumber", "作业次数", String.valueOf(value.getJobNumber()), "次", "dock-osd");
            }
        }), dock.getDockOsdModule()::cancelListenDockJobNumber);

        state.subscribe(dock.getDockOsdModule().listenDockPowerState((DockPowerState value) -> {
            if (value != null) {
                recordOsd(state, "electricSupplyVoltage", "市电电压", String.valueOf(value.getElectricSupplyVoltage()), "V", "dock-osd");
                recordOsd(state, "workingVoltage", "工作电压", String.valueOf(value.getWorkingVoltage()), "V", "dock-osd");
                recordOsd(state, "workingCurrent", "工作电流", String.valueOf(value.getWorkingCurrent()), "A", "dock-osd");
            }
        }), dock.getDockOsdModule()::cancelListenDockPowerState);

        state.subscribe(dock.getDockOsdModule().listenDockStorageState((DockStorageState value) -> {
            if (value != null) {
                recordOsd(state, "storageTotal", "存储总量", String.valueOf(value.getTotal()), "", "dock-osd");
                recordOsd(state, "storageUsed", "已用存储", String.valueOf(value.getUsed()), "", "dock-osd");
            }
        }), dock.getDockOsdModule()::cancelListenDockStorageState);

        state.subscribe(dock.getDockOsdModule().listenDockNetworkState((DockNetworkState value) -> {
            if (value != null) {
                recordOsd(state, "networkType", "网络类型", String.valueOf(value.getType()), "", "dock-osd");
                recordOsd(state, "networkQuality", "网络质量", String.valueOf(value.getQuality()), "", "dock-osd");
                recordOsd(state, "networkRate", "网络速率", String.valueOf(value.getRate()), "", "dock-osd");
            }
        }), dock.getDockOsdModule()::cancelListenDockNetworkState);

        state.subscribe(dock.getDockOsdModule().listenDockMeteorologicalInfo((DockMeteorologicalInfo value) -> {
            if (value != null) {
                recordOsd(state, "temperature", "舱内温度", fmt(value.getTemperature()), "°C", "dock-osd");
                recordOsd(state, "environmentTemperature", "环境温度", fmt(value.getEnvironmentTemperature()), "°C", "dock-osd");
                recordOsd(state, "humidity", "环境湿度", fmtU16(value.getHumidity()), "%", "dock-osd");
                recordOsd(state, "windSpeed", "风速", fmt(value.getWindSpeed()), "m/s", "dock-osd");
                recordOsd(state, "rainfall", "降雨量", fmtU16(value.getRainfall()), "", "dock-osd");
            }
        }), dock.getDockOsdModule()::cancelListenDockMeteorologicalInfo);

        state.subscribe(dock.getDockOsdModule().listenDockDroneChargeState((DockDroneChargeState value) -> {
            if (value != null) {
                recordOsd(state, "droneChargeState", "飞机充电状态", String.valueOf(value.getState()), "", "dock-osd");
                recordOsd(state, "droneChargeCapacity", "飞机电量", String.valueOf(value.getCapacityPercent()), "%", "dock-osd");
            }
        }), dock.getDockOsdModule()::cancelListenDockDroneChargeState);

        state.subscribe(dock.getDockOsdModule().listenDockModeCode((DockModeCode value) -> {
            if (value != null) {
                recordOsd(state, "dockModeCode", "机场工作模式", String.valueOf(value.getModeCode()), "", "dock-osd");
            }
        }), dock.getDockOsdModule()::cancelListenDockModeCode);

        state.subscribe(dock.getDockOsdModule().listenDockAlarmState((DockAlarmState value) -> {
            if (value != null) {
                recordOsd(state, "alarmState", "告警状态", String.valueOf(value.getAlarmState()), "", "dock-osd");
            }
        }), dock.getDockOsdModule()::cancelListenDockAlarmState);
    }

    private void subscribeDrone(DeviceState state, Drone drone) {
        state.subscribe(drone.getDeviceStateModule().listenDroneOnlineStatus(status -> {
            if (status != null) {
                state.applyOnline(status.isOnline(), clock.millis(), this);
            }
        }), drone.getDeviceStateModule()::cancelListenDroneOnlineStatus);

        state.subscribe(drone.getDroneOsdModule().listenAircraftLocation((AircraftLocation location) -> {
            if (location == null) {
                return;
            }
            state.updateLocation(location.getLatitude(), location.getLongitude(),
                    location.getHeight(), clock.millis());
            state.elevation = location.getElevation();
            recordOsd(state, "latitude", "纬度", fmtCoord(location.getLatitude()), "°", "drone-osd");
            recordOsd(state, "longitude", "经度", fmtCoord(location.getLongitude()), "°", "drone-osd");
            recordOsd(state, "height", "相对高度", fmt(location.getHeight()), "m", "drone-osd");
            recordOsd(state, "elevation", "海拔高度", fmt(location.getElevation()), "m", "drone-osd");
        }), drone.getDroneOsdModule()::cancelListenAircraftLocation);

        state.subscribe(drone.getDroneOsdModule().listenAircraftAttitude((AircraftAttitude value) -> {
            if (value != null) {
                state.attitudeHead = value.getAttitudeHead();
                state.attitudePitch = value.getAttitudePitch();
                state.attitudeRoll = value.getAttitudeRoll();
                recordOsd(state, "attitudeHead", "航向角", fmt(value.getAttitudeHead()), "°", "drone-osd");
                recordOsd(state, "attitudePitch", "俯仰角", fmt(value.getAttitudePitch()), "°", "drone-osd");
                recordOsd(state, "attitudeRoll", "横滚角", fmt(value.getAttitudeRoll()), "°", "drone-osd");
            }
        }), drone.getDroneOsdModule()::cancelListenAircraftAttitude);

        state.subscribe(drone.getDroneOsdModule().listenAircraftBatteryInfo((AircraftBatteryInfo value) -> {
            if (value != null) {
                recordOsd(state, "batteryCapacity", "电池电量", String.valueOf(value.getCapacityPercent()), "%", "drone-osd");
                recordOsd(state, "remainFlightTime", "剩余飞行时间", String.valueOf(value.getRemainFlightTime()), "s", "drone-osd");
                recordOsd(state, "returnHomePower", "返航电量", String.valueOf(value.getReturnHomePower()), "%", "drone-osd");
                recordOsd(state, "landingPower", "降落电量", String.valueOf(value.getLandingPower()), "%", "drone-osd");
            }
        }), drone.getDroneOsdModule()::cancelListenAircraftBatteryInfo);

        state.subscribe(drone.getDroneOsdModule().listenAircraftSpeed((AircraftSpeed value) -> {
            if (value != null) {
                recordOsd(state, "horizontalSpeed", "水平速度", fmt(value.getHorizontalSpeed()), "m/s", "drone-osd");
                recordOsd(state, "verticalSpeed", "垂直速度", fmt(value.getVerticalSpeed()), "m/s", "drone-osd");
            }
        }), drone.getDroneOsdModule()::cancelListenAircraftSpeed);

        state.subscribe(drone.getDroneOsdModule().listenAircraftModeCode((AircraftModeCode value) -> {
            if (value != null && value.getModeCode() != null) {
                recordOsd(state, "modeCode", "飞行模式", value.getModeCode().name(), "", "drone-osd");
            }
        }), drone.getDroneOsdModule()::cancelListenAircraftModeCode);

        state.subscribe(drone.getDroneOsdModule().listenAircraftPositionState((AircraftPositionState value) -> {
            if (value != null) {
                recordOsd(state, "isFixed", "定位状态", value.getIsFixed() == 1 ? "已定位" : "未定位", "", "drone-osd");
                recordOsd(state, "positionQuality", "定位精度", String.valueOf(value.getQuality()), "", "drone-osd");
                recordOsd(state, "gpsNumber", "GPS 星数", String.valueOf(value.getGpsNumber()), "", "drone-osd");
                recordOsd(state, "rtkNumber", "RTK 星数", String.valueOf(value.getRtkNumber()), "", "drone-osd");
            }
        }), drone.getDroneOsdModule()::cancelListenAircraftPositionState);

        state.subscribe(drone.getDroneOsdModule().listenAircraftHomeDistance((AircraftHomeDistance value) -> {
            if (value != null) {
                recordOsd(state, "homeDistance", "距返航点", fmt(value.getHomeDistance()), "m", "drone-osd");
            }
        }), drone.getDroneOsdModule()::cancelListenAircraftHomeDistance);

        state.subscribe(drone.getDroneOsdModule().listenAircraftPayloadsGimbalAttitude((AircraftPayloadsGimbalAttitude value) -> {
            if (value == null || value.getPayloadsGimbalAttitude() == null) {
                return;
            }
            for (AircraftPayloadGimbalAttitude gimbal : value.getPayloadsGimbalAttitude()) {
                if (gimbal == null) {
                    continue;
                }
                String payloadIndex = gimbal.getPayloadIndex();
                if (payloadIndex != null && !payloadIndex.isBlank()) {
                    state.gimbals.put(payloadIndex, new GimbalAttitude(
                            gimbal.getGimbalPitch(), gimbal.getGimbalRoll(), gimbal.getGimbalYaw()));
                }
                String prefix = "gimbal." + gimbal.getPayloadIndex() + ".";
                recordOsd(state, prefix + "pitch", "云台俯仰", fmt(gimbal.getGimbalPitch()), "°", "drone-osd");
                recordOsd(state, prefix + "roll", "云台横滚", fmt(gimbal.getGimbalRoll()), "°", "drone-osd");
                recordOsd(state, prefix + "yaw", "云台偏航", fmt(gimbal.getGimbalYaw()), "°", "drone-osd");
            }
        }), drone.getDroneOsdModule()::cancelListenAircraftPayloadsGimbalAttitude);
    }

    private void cancelListeners(DeviceState state) {
        state.cancelAll();
    }

    private void recordOsd(DeviceState state, String key, String label, String value, String unit, String source) {
        if (value == null) {
            return;
        }
        long at = clock.millis();
        OsdFieldView previous = state.putOsdField(key, new OsdFieldView(key, label, value, unit, at, source));
        boolean changed = previous == null || !previous.value().equals(value) || !unitEquals(previous.unit(), unit);
        if (!changed) {
            return;
        }
        long seq = changeSeq.incrementAndGet();
        OsdChangeView change = new OsdChangeView(seq, state.sn, key, label, value,
                previous == null ? null : previous.value(), unit, at, source);
        state.appendChange(change);
        eventStream.publish("osd", change);
    }

    private void recordOnlineChange(DeviceState state, boolean online, long at) {
        OsdFieldView previous = state.putOsdField("online",
                new OsdFieldView("online", "在线状态", online ? "在线" : "离线", "", at, "device-state"));
        boolean changed = previous == null || !previous.value().equals(online ? "在线" : "离线");
        if (!changed) {
            return;
        }
        long seq = changeSeq.incrementAndGet();
        OsdChangeView change = new OsdChangeView(seq, state.sn, "online", "在线状态",
                online ? "在线" : "离线", previous == null ? null : previous.value(), "", at, "device-state");
        state.appendChange(change);
        eventStream.publish("osd", change);
        Map<String, Object> payload = new LinkedHashMap<>();
        payload.put("sn", state.sn);
        payload.put("name", state.displayName());
        payload.put("deviceClass", state.deviceClass);
        payload.put("online", online);
        payload.put("at", at);
        eventStream.publish("device", payload);
    }

    private static boolean unitEquals(String a, String b) {
        return a == null ? b == null : a.equals(b);
    }

    private DeviceTreeNode toNode(DeviceState state, Map<String, List<DeviceState>> children, int depth) {
        List<DeviceTreeNode> childNodes = List.of();
        if (depth < 4) {
            List<DeviceState> list = children.getOrDefault(state.sn, List.of());
            if (!list.isEmpty()) {
                List<DeviceTreeNode> nodes = new ArrayList<>(list.size());
                for (DeviceState child : list) {
                    nodes.add(toNode(child, children, depth + 1));
                }
                childNodes = List.copyOf(nodes);
            }
        }
        return new DeviceTreeNode(state.sn, state.displayName(), state.deviceName,
                state.modelKey, state.modelName(), state.deviceClass, state.parentSn,
                state.online, childNodes);
    }

    private static void sortSnapshots(List<DeviceSnapshot> snapshots) {
        snapshots.sort(Comparator
                .comparingInt((DeviceSnapshot device) -> isDockClass(device.deviceClass()) ? 0 : 1)
                .thenComparing(device -> !device.online())
                .thenComparing(DeviceSnapshot::name, String.CASE_INSENSITIVE_ORDER));
    }

    private static Map<String, Object> dockProperties(DockStatusPropertiesResult properties) {
        Map<String, Object> map = new LinkedHashMap<>();
        if (properties == null) {
            return map;
        }
        map.put("accTime", properties.getAccTime());
        map.put("acdcPowerInput", properties.getAcdcPowerInput());
        map.put("electricSupplyVoltage", properties.getElectricSupplyVoltage());
        map.put("workingVoltage", properties.getWorkingVoltage());
        map.put("environmentTemperature", properties.getEnvironmentTemperature());
        map.put("temperature", properties.getTemperature());
        map.put("humidity", sentinelOrNull(properties.getHumidity()));
        map.put("rainfall", sentinelOrNull(properties.getRainfall()));
        map.put("jobNumber", properties.getJobNumber());
        map.put("poeLinkStatus", properties.getPoeLinkStatus());
        map.put("poePowerOutput", properties.getPoePowerOutput());
        if (properties.getNetworkState() != null) {
            var value = properties.getNetworkState();
            map.put("networkState.type", value.getType());
            map.put("networkState.quality", value.getQuality());
            map.put("networkState.rate", value.getRate());
        }
        if (properties.getPositionState() != null) {
            var value = properties.getPositionState();
            map.put("positionState.gpsNumber", value.getGpsNumber());
            map.put("positionState.rtkNumber", value.getRtkNumber());
            map.put("positionState.fixed", value.getFixed());
            map.put("positionState.quality", value.getQuality());
            map.put("positionState.calibration", value.getCalibration());
        }
        if (properties.getAlternateLandPoint() != null) {
            var value = properties.getAlternateLandPoint();
            map.put("alternateLandPoint.configured", value.getConfigured());
            map.put("alternateLandPoint.latitude", value.getLatitude());
            map.put("alternateLandPoint.longitude", value.getLongitude());
            map.put("alternateLandPoint.height", value.getHeight());
            map.put("alternateLandPoint.safeLandHeight", value.getSafeLandHeight());
        }
        if (properties.getBackupBattery() != null) {
            var value = properties.getBackupBattery();
            map.put("backupBattery.switchState", value.getSwitchState());
            map.put("backupBattery.temperature", value.getTemperature());
            map.put("backupBattery.voltage", value.getVoltage());
        }
        if (properties.getTiltAngle() != null) {
            var value = properties.getTiltAngle();
            map.put("tiltAngle.valid", value.getValid());
            map.put("tiltAngle.value", value.getValue());
        }
        if (properties.getAirConditioner() != null) {
            var value = properties.getAirConditioner();
            map.put("airConditioner.state", value.getAirConditionerState());
            map.put("airConditioner.switchTime", value.getSwitchTime());
        }
        return map;
    }

    private static Map<String, Object> droneProperties(DroneStatusPropertiesResult properties) {
        Map<String, Object> map = new LinkedHashMap<>();
        if (properties == null) {
            return map;
        }
        map.put("heightLimit", properties.getHeightLimit());
        map.put("homeDistance", properties.getHomeDistance());
        map.put("homeLatitude", properties.getHomeLatitude());
        map.put("homeLongitude", properties.getHomeLongitude());
        map.put("horizontalSpeed", properties.getHorizontalSpeed());
        map.put("verticalSpeed", properties.getVerticalSpeed());
        map.put("modeCode", properties.getModeCode());
        map.put("modeCodeReason", properties.getModeCodeReason());
        map.put("nightLightsState", properties.getNightLightsState());
        map.put("remainingPowerForReturnHome", properties.getRemainingPowerForReturnHome());
        map.put("lowBatteryWarningThreshold", properties.getLowBatteryWarningThreshold());
        map.put("seriousLowBatteryWarningThreshold", properties.getSeriousLowBatteryWarningThreshold());
        map.put("totalFlightDistance", properties.getTotalFlightDistance());
        map.put("totalFlightSorties", properties.getTotalFlightSorties());
        map.put("totalFlightTime", properties.getTotalFlightTime());
        if (properties.getBattery() != null) {
            var value = properties.getBattery();
            map.put("battery.capacityPercent", value.getCapacityPercent());
            map.put("battery.landingPower", value.getLandingPower());
            map.put("battery.remainFlightTime", value.getRemainFlightTime());
            map.put("battery.remainJobTime", sentinelOrNull(value.getRemainJobTime()));
            map.put("battery.returnHomePower", value.getReturnHomePower());
        }
        if (properties.getPositionState() != null) {
            var value = properties.getPositionState();
            map.put("positionState.gpsNumber", value.getGpsNumber());
            map.put("positionState.rtkNumber", value.getRtkNumber());
            map.put("positionState.fixed", value.getFixed());
            map.put("positionState.quality", value.getQuality());
        }
        if (properties.getStorage() != null) {
            var value = properties.getStorage();
            map.put("storage.total", value.getTotal());
            map.put("storage.used", value.getUsed());
        }
        if (properties.getObstacleAvoidance() != null) {
            var value = properties.getObstacleAvoidance();
            map.put("obstacleAvoidance.horizon", value.getHorizon());
            map.put("obstacleAvoidance.upside", value.getUpside());
            map.put("obstacleAvoidance.downside", value.getDownside());
        }
        if (properties.getDistanceLimitStatus() != null) {
            var value = properties.getDistanceLimitStatus();
            map.put("distanceLimitStatus.state", value.getState());
            map.put("distanceLimitStatus.distanceLimit", value.getDistanceLimit());
            map.put("distanceLimitStatus.nearDistanceLimit", value.getNearDistanceLimit());
        }
        return map;
    }

    private static Integer sentinelOrNull(int value) {
        return value == 0x7FFF || value == 0xFFFF ? null : value;
    }

    private static boolean isDockClass(String deviceClass) {
        return deviceClass != null && DOCK_CLASSES.contains(deviceClass);
    }

    private static boolean isValidCoordinate(double latitude, double longitude) {
        return Double.isFinite(latitude) && Double.isFinite(longitude)
                && latitude >= -90.0 && latitude <= 90.0
                && longitude >= -180.0 && longitude <= 180.0
                && !(Math.abs(latitude) < 1e-7 && Math.abs(longitude) < 1e-7);
    }

    private static String fmtCoord(double value) {
        if (!Double.isFinite(value)) {
            return "-";
        }
        return String.format(java.util.Locale.ROOT, "%.6f", value);
    }

    private static String fmtU16(int value) {
        if (value == 0x7FFF || value == 0xFFFF) {
            return "-";
        }
        return String.valueOf(value);
    }

    private static String fmt(double value) {
        if (!Double.isFinite(value)) {
            return "-";
        }
        if (Math.abs(value - Math.rint(value)) < 1e-9) {
            return String.valueOf((long) Math.rint(value));
        }
        return String.format(java.util.Locale.ROOT, "%.2f", value);
    }

    private static String describeError(FlightHubError error) {
        StringBuilder builder = new StringBuilder(String.valueOf(error.getErrorCode()));
        String serverMessage = error.getServerMessage();
        if (serverMessage != null && !serverMessage.isBlank()) {
            builder.append(" - ").append(serverMessage);
        }
        if (error.getHttpCode() != 0) {
            builder.append("（HTTP ").append(error.getHttpCode()).append('）');
        }
        return builder.toString();
    }

    private static String describeThrowable(Throwable throwable) {
        String message = throwable.getMessage();
        if (message == null || message.isBlank()) {
            return throwable.getClass().getSimpleName();
        }
        return message;
    }

    private record FetchResult<T>(T value, String error) {
    }

    // ------------------------------------------------------------------
    // 设备状态
    // ------------------------------------------------------------------

    /** 单个云台的原始姿态角，单位：度。 */
    public record GimbalAttitude(double pitch, double roll, double yaw) {
    }

    /** 最近一次 OSD 回调的原始遥测值；未知时为 null。 */
    public record RawTelemetry(
            Double latitude,
            Double longitude,
            Double height,
            Double elevation,
            Double attitudeHead,
            Double attitudePitch,
            Double attitudeRoll,
            Map<String, GimbalAttitude> gimbals
    ) {
        /** 优先指定负载，其次主云台（99-*），最后任意一路。 */
        public GimbalAttitude gimbal(String preferredPayload) {
            if (gimbals == null || gimbals.isEmpty()) {
                return null;
            }
            if (preferredPayload != null) {
                GimbalAttitude preferred = gimbals.get(preferredPayload);
                if (preferred != null) {
                    return preferred;
                }
            }
            for (Map.Entry<String, GimbalAttitude> entry : gimbals.entrySet()) {
                if (entry.getKey() != null && entry.getKey().startsWith("99-")) {
                    return entry.getValue();
                }
            }
            return gimbals.values().iterator().next();
        }
    }

    private static final class DeviceState {

        private final String sn;
        private final Object subscriptionLock = new Object();
        private final Object osdLock = new Object();
        private final List<ListenHandle> handles = new CopyOnWriteArrayList<>();
        private final Map<String, OsdFieldView> osdFields = new LinkedHashMap<>();
        private final Deque<OsdChangeView> changes = new ArrayDeque<>();
        private long changeCount;

        private volatile String deviceName = "";
        private volatile String nickname = "";
        private volatile String modelKey = "";
        private volatile String modelName = "";
        private volatile String deviceClass = "";
        private volatile String parentSn;

        private volatile boolean online;
        private volatile Double latitude;
        private volatile Double longitude;
        private volatile Double height;
        private volatile Long locatedAt;
        private volatile Double elevation;
        private volatile Double attitudeHead;
        private volatile Double attitudePitch;
        private volatile Double attitudeRoll;
        private final Map<String, GimbalAttitude> gimbals = new ConcurrentHashMap<>();

        private volatile DeviceDetailInfo cachedDetail;
        private volatile long detailFetchedAt;

        private boolean subscribed;

        private DeviceState(String sn) {
            this.sn = sn;
        }

        private void updateMetadata(Device device, String parent) {
            String name = device.getDeviceName();
            if (name != null) {
                deviceName = name;
            }
            String nick = device.getNickname();
            if (nick != null) {
                nickname = nick;
            }
            String model = device.getModelKey();
            if (model != null) {
                modelKey = model;
            }
            String cls = device.getDeviceClass();
            if (cls != null) {
                deviceClass = cls;
            }
            if (parent != null && !parent.isBlank()) {
                parentSn = parent;
            }
        }

        private void applyOnline(boolean value, long at, DeviceSdkService service) {
            boolean changed = online != value;
            online = value;
            if (changed) {
                service.recordOnlineChange(this, value, at);
            }
        }

        private void updateLocation(double lat, double lng, double h, long at) {
            if (!isValidCoordinate(lat, lng)) {
                return;
            }
            latitude = lat;
            longitude = lng;
            height = h;
            locatedAt = at;
        }

        private RawTelemetry rawTelemetry() {
            return new RawTelemetry(latitude, longitude, height, elevation,
                    attitudeHead, attitudePitch, attitudeRoll, Map.copyOf(gimbals));
        }

        private String displayName() {
            if (nickname != null && !nickname.isBlank()) {
                return nickname;
            }
            if (deviceName != null && !deviceName.isBlank()) {
                return deviceName;
            }
            return sn;
        }

        private String modelName() {
            if (modelName != null && !modelName.isBlank()) {
                return modelName;
            }
            DeviceDetailInfo detail = cachedDetail;
            if (detail != null && detail.getModelInfo() != null && detail.getModelInfo().getName() != null) {
                return detail.getModelInfo().getName();
            }
            return modelKey;
        }

        private boolean isDock() {
            return isDockClass(deviceClass);
        }

        private DeviceSnapshot toSnapshot(Map<String, String> nameBySn) {
            Double lat = latitude;
            Double lng = longitude;
            if (lat == null || lng == null) {
                lat = null;
                lng = null;
            }
            String parentName = parentSn == null ? null : nameBySn.get(parentSn);
            return new DeviceSnapshot(sn, displayName(), modelName(), modelKey, deviceClass,
                    parentSn, parentName, online, lat, lng, height, locatedAt);
        }

        private DeviceDetailView toDetail(DeviceDetailInfo info, String detailError) {
            List<SubDeviceView> subDevices = new ArrayList<>();
            if (info != null && info.getSubDevices() != null) {
                for (SubDeviceInfo sub : info.getSubDevices()) {
                    if (sub == null) {
                        continue;
                    }
                    ModelInfo model = sub.getModelInfo();
                    subDevices.add(new SubDeviceView(sub.getDeviceSn(), sub.getNickname(),
                            model == null ? null : model.getKey(),
                            model == null ? null : model.getName(),
                            model == null ? null : model.getDeviceClass(),
                            sub.isOnline(), sub.getDeviceFirmwareVersion(),
                            sub.getDeviceFirmwareStatus(), sub.getDeviceWorkingStatus()));
                }
            }
            ModelInfo model = info == null ? null : info.getModelInfo();
            Boolean infoOnline = info == null ? null : info.isOnline();
            return new DeviceDetailView(
                    sn,
                    displayName(),
                    deviceName,
                    nickname,
                    model != null ? model.getKey() : modelKey,
                    model != null ? model.getName() : modelName(),
                    model != null ? model.getDeviceClass() : deviceClass,
                    parentSn,
                    infoOnline != null ? infoOnline : online,
                    latitude,
                    longitude,
                    height,
                    locatedAt,
                    info != null ? info.getDeviceFirmwareVersion() : null,
                    info != null ? info.getDeviceFirmwareStatus() : null,
                    info != null ? info.getDeviceWorkingStatus() : null,
                    info != null ? info.getCompleteMachineSn() : null,
                    info != null ? (long) info.getDeviceAddTime() : null,
                    List.copyOf(subDevices),
                    info != null,
                    detailError);
        }

        private DeviceDetailInfo rawDetail() {
            return cachedDetail;
        }

        private boolean detailIsStale(long now, long ttl) {
            DeviceDetailInfo detail = cachedDetail;
            return detail == null || now - detailFetchedAt >= ttl;
        }

        private void setDetail(DeviceDetailInfo detail, long now) {
            cachedDetail = detail;
            detailFetchedAt = now;
            if (detail.getModelInfo() != null && detail.getModelInfo().getName() != null) {
                modelName = detail.getModelInfo().getName();
            }
        }

        private OsdSnapshotView osdSnapshot() {
            synchronized (osdLock) {
                List<OsdFieldView> fields = new ArrayList<>(osdFields.values());
                fields.sort(Comparator.comparing(OsdFieldView::key));
                long updatedAt = fields.stream()
                        .mapToLong(field -> field.updatedAt() == null ? 0L : field.updatedAt())
                        .max()
                        .orElse(0L);
                return new OsdSnapshotView(sn, online, updatedAt == 0L ? null : updatedAt, changeCount, fields);
            }
        }

        private OsdChangePage changes(long since, int limit) {
            synchronized (osdLock) {
                List<OsdChangeView> items = new ArrayList<>();
                for (OsdChangeView change : changes) {
                    if (change.seq() > since) {
                        items.add(change);
                    }
                }
                if (items.size() > limit) {
                    items = items.subList(items.size() - limit, items.size());
                }
                long latest = changes.isEmpty() ? 0L : changes.peekLast().seq();
                return new OsdChangePage(sn, latest, List.copyOf(items));
            }
        }

        private OsdFieldView putOsdField(String key, OsdFieldView value) {
            synchronized (osdLock) {
                return osdFields.put(key, value);
            }
        }

        private void appendChange(OsdChangeView change) {
            synchronized (osdLock) {
                changeCount++;
                changes.addLast(change);
                while (changes.size() > MAX_CHANGES_PER_DEVICE) {
                    changes.removeFirst();
                }
            }
        }

        private boolean beginSubscriptionAttempt() {
            synchronized (subscriptionLock) {
                if (subscribed) {
                    return false;
                }
                subscribed = true;
                return true;
            }
        }

        private void subscribe(int listenId, IntConsumer cancel) {
            if (listenId < 0) {
                log.warn("设备 {} 的监听注册失败，返回 id={}", sn, listenId);
                return;
            }
            handles.add(new ListenHandle(listenId, cancel));
        }

        private int listenCount() {
            return handles.size();
        }

        private void cancelAll() {
            for (ListenHandle handle : new ArrayList<>(handles)) {
                try {
                    handle.cancel().accept(handle.id());
                } catch (Throwable t) {
                    log.debug("取消设备监听失败 sn={} id={}", sn, handle.id(), t);
                }
            }
            handles.clear();
            synchronized (subscriptionLock) {
                subscribed = false;
            }
        }

        private record ListenHandle(int id, IntConsumer cancel) {
        }
    }
}
