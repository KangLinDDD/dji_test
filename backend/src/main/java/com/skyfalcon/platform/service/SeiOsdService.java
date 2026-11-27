package com.skyfalcon.platform.service;

import com.dji.flighthubsdk.bean.ArSeiInfo;
import com.dji.flighthubsdk.bean.FlightHubError;
import com.dji.flighthubsdk.bean.FovSeiInfo;
import com.dji.flighthubsdk.bean.LiveInfo;
import com.dji.flighthubsdk.bean.LiveStreamStartResult;
import com.dji.flighthubsdk.core.Drone;
import com.dji.flighthubsdk.core.LiveModule;
import com.skyfalcon.platform.model.DeviceSnapshot;
import com.skyfalcon.platform.model.OsdChangePage;
import com.skyfalcon.platform.model.OsdFieldView;
import com.skyfalcon.platform.model.OsdSnapshotView;
import jakarta.annotation.PreDestroy;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.NoSuchElementException;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.Executors;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicLong;
import java.util.concurrent.atomic.AtomicReference;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Service;

/**
 * SEI 与 OSD 实时接入。
 *
 * <p>SEI（帧级）通过 {@link LiveModule#subscribeArSeiInfo} / {@link LiveModule#subscribeFovSeiInfo}
 * 获取，前提是直播已成功开启；OSD（秒级）直接复用 {@link DeviceSdkService} 已订阅的遥测字段。
 * 两路数据合并后通过 {@link TelemetryWebSocketHandler} 广播到前端。
 *
 * <p>AR 与 FOV 是两路独立回调：各自缓存最新值，AR 到达时合并下发，保证前端拿到的每一帧
 * 都包含最新的姿态与视场参数。
 */
@Service
public class SeiOsdService {

    private static final Logger log = LoggerFactory.getLogger(SeiOsdService.class);
    private static final long RANGE_WAIT_MS = 10_000L;
    private static final long LIVE_START_WAIT_MS = 20_000L;
    private static final long EMIT_INTERVAL_MS = 25L;
    private static final long SIMULATION_INTERVAL_MS = 33L;
    /** 设备侧 OSD 固定约 0.5Hz（2 秒一更），广播节拍与设备上报保持一致。 */
    private static final long OSD_BROADCAST_TICKS = 2L;
    private static final double EARTH_RADIUS_M = 6_371_393D;
    // 模拟视场按主相机广角档位固定取值，仅用于绘制视锥，不代表实际相机参数。
    private static final long SIM_FOV_HORIZONTAL_UM = 9_600L;
    private static final long SIM_FOV_VERTICAL_UM = 7_200L;
    private static final long SIM_FOCAL_LENGTH_UM = 6_700L;

    private final DeviceSdkService deviceSdkService;
    private final TelemetryWebSocketHandler broadcaster;
    private final Object lock = new Object();

    private volatile Session session;
    private volatile String lastError;
    private ScheduledExecutorService scheduler;
    private ScheduledExecutorService simulation;
    private long osdSeq;
    private long statsTicks;

    public SeiOsdService(DeviceSdkService deviceSdkService, TelemetryWebSocketHandler broadcaster) {
        this.deviceSdkService = deviceSdkService;
        this.broadcaster = broadcaster;
    }

    // ------------------------------------------------------------------
    // 生命周期
    // ------------------------------------------------------------------

    public SeiStatusView start(String droneSn) {
        synchronized (lock) {
            String sn = droneSn == null ? "" : droneSn.trim();
            if (sn.isEmpty()) {
                throw new IllegalArgumentException("请选择飞机");
            }
            Session current = session;
            if (current != null && sn.equals(current.droneSn)) {
                return status();
            }
            stopLocked();

            DeviceSnapshot droneDevice = deviceSdkService.snapshotsBySn().get(sn);
            if (droneDevice == null || "drone".equalsIgnoreCase(droneDevice.deviceClass()) == false) {
                throw new NoSuchElementException("飞机不存在：" + sn);
            }
            if (!droneDevice.online()) {
                throw new IllegalStateException("飞机当前离线，无法开启直播与 SEI 订阅");
            }
            String dockSn = droneDevice.parentSn();
            if (dockSn == null || dockSn.isBlank()) {
                throw new IllegalStateException("未找到飞机所属机场，无法确定 GND 原点");
            }
            Drone drone = deviceSdkService.drone(sn);
            if (drone == null) {
                throw new IllegalStateException("SDK 尚未返回飞机句柄，请稍后重试");
            }

            Session candidate = new Session(sn, dockSn, drone);
            refreshPositions(candidate);
            session = candidate;
            try {
                LiveInfo liveInfo = selectPayload(candidate);
                candidate.liveInfo = liveInfo;
                LiveModule live = drone.getLiveStream(liveInfo);
                if (live == null) {
                    throw new IllegalStateException("直播模块不可用，请确认负载已就绪");
                }
                candidate.live = live;
                boolean liveChannelReady = startLive(candidate);
                try {
                    subscribeSei(candidate);
                } catch (RuntimeException error) {
                    if (liveChannelReady) {
                        throw error;
                    }
                    log.warn("SEI 订阅不可用（{}），改由 OSD 生成模拟 SEI", describeThrowable(error));
                }
                if (!liveChannelReady) {
                    startSimulation(candidate);
                }
                candidate.startedAt = System.currentTimeMillis();
                startScheduler();
                lastError = null;
                log.info("SEI 会话已开启：drone={} dock={} payload={} video={} simulated={}",
                        sn, dockSn, liveInfo.getPayloadIndex(), liveInfo.getVideoId(), candidate.simulated);
                broadcastStatus();
                return status();
            } catch (RuntimeException error) {
                lastError = describeThrowable(error);
                cleanup(candidate);
                session = null;
                broadcastStatus();
                throw error instanceof SeiException || error instanceof IllegalArgumentException
                        || error instanceof NoSuchElementException
                        ? error
                        : new SeiException("开启 SEI 失败：" + lastError);
            }
        }
    }

    public SeiStatusView stop() {
        synchronized (lock) {
            stopLocked();
            lastError = null;
            broadcastStatus();
            return status();
        }
    }

    public SeiStatusView status() {
        Session current = session;
        if (current == null) {
            return new SeiStatusView(false, null, null, null, null, 0, 0, 0, 0, 0,
                    broadcaster.clientCount(), lastError, false, null);
        }
        return new SeiStatusView(
                true,
                current.droneSn,
                current.dockSn,
                current.liveInfo == null ? null : current.liveInfo.getPayloadIndex(),
                current.liveInfo == null ? null : current.liveInfo.getVideoId(),
                current.startedAt,
                current.arFrames.get(),
                current.fovFrames.get(),
                round(current.arHz),
                round(current.fovHz),
                broadcaster.clientCount(),
                lastError,
                current.simulated,
                current.simulationReason);
    }

    /** 当前 OSD 快照，供页面首次加载立即填充。 */
    public Map<String, Object> osdSnapshot(String droneSn) {
        Map<String, Object> payload = new LinkedHashMap<>();
        payload.put("type", "osd");
        payload.put("ts", System.currentTimeMillis());
        fillOsd(payload, droneSn);
        return payload;
    }

    private void stopLocked() {
        Session current = session;
        if (current == null) {
            return;
        }
        session = null;
        cleanup(current);
        log.info("SEI 会话已停止：drone={}", current.droneSn);
    }

    private void cleanup(Session current) {
        LiveModule live = current.live;
        if (live != null) {
            if (current.arListenId >= 0) {
                try {
                    live.unSubscribeArSeiInfo(current.arListenId);
                } catch (Exception ignored) {
                    // 退订失败不影响后续清理
                }
                current.arListenId = -1;
            }
            if (current.fovListenId >= 0) {
                try {
                    live.unSubscribeFovSeiInfo(current.fovListenId);
                } catch (Exception ignored) {
                    // 忽略
                }
                current.fovListenId = -1;
            }
            try {
                live.stop();
            } catch (Exception ignored) {
                // 忽略
            }
        }
        if (current.rangeListenId >= 0 && current.drone != null) {
            try {
                current.drone.getLiveDeviceModule()
                        .cancelListenLiveAvailableRange(current.rangeListenId);
            } catch (Exception ignored) {
                // 忽略
            }
            current.rangeListenId = -1;
        }
        stopSimulation();
        stopScheduler();
    }

    // ------------------------------------------------------------------
    // 直播与 SEI 订阅
    // ------------------------------------------------------------------

    private LiveInfo selectPayload(Session session) {
        CountDownLatch latch = new CountDownLatch(1);
        AtomicReference<List<LiveInfo>> rangesRef = new AtomicReference<>(List.of());
        int listenId = session.drone.getLiveDeviceModule().listenLiveAvailableRange(ranges -> {
            if (ranges == null || ranges.isEmpty()) {
                return;
            }
            rangesRef.set(new ArrayList<>(ranges));
            latch.countDown();
        });
        session.rangeListenId = listenId;

        try {
            if (!latch.await(RANGE_WAIT_MS, TimeUnit.MILLISECONDS)) {
                throw new SeiException("等待可用直播负载超时，请确认飞机已开机且负载在线");
            }
        } catch (InterruptedException error) {
            Thread.currentThread().interrupt();
            throw new SeiException("等待直播负载被中断");
        }

        List<LiveInfo> ranges = rangesRef.get();
        LiveInfo selected = null;
        // 同一架飞机可能同时暴露 FPV 与主云台两路负载，SEI 姿态来自主云台，优先选主相机。
        for (LiveInfo info : ranges) {
            if (session.droneSn.equals(info.getDeviceSn())
                    && info.getPayloadIndex() != null
                    && info.getPayloadIndex().startsWith("99-")) {
                selected = info;
                break;
            }
        }
        if (selected == null) {
            for (LiveInfo info : ranges) {
                if (session.droneSn.equals(info.getDeviceSn())) {
                    selected = info;
                    break;
                }
            }
        }
        if (selected == null && !ranges.isEmpty()) {
            selected = ranges.get(0);
        }
        if (selected == null) {
            throw new SeiException("没有可用的直播负载");
        }
        return selected;
    }

    /**
     * @return true 表示建立了真实 RTC 通道，SEI 回调可用；false 表示只拿到了拉流地址，
     *         通道不可用，需要按 OSD 遥测生成模拟 SEI。
     */
    private boolean startLive(Session session) {
        CountDownLatch latch = new CountDownLatch(1);
        AtomicReference<FlightHubError> errorRef = new AtomicReference<>();
        session.live.start(error -> {
            errorRef.set(error);
            latch.countDown();
        });
        try {
            if (!latch.await(LIVE_START_WAIT_MS, TimeUnit.MILLISECONDS)) {
                throw new SeiException("开启直播超时");
            }
        } catch (InterruptedException error) {
            Thread.currentThread().interrupt();
            throw new SeiException("开启直播被中断");
        }
        FlightHubError error = errorRef.get();
        if (error != null && !error.isSuccess()) {
            // SRS/WHEP 底座下 start() 依赖 SDK 内部 DRTC 通道，通道不可用时回退到
            // startWithURL()：它只取拉流地址、由 SDK 自行建立 WebRTC 播放（WHEP）。
            String primaryError = describe(error);
            if (tryStartWithUrl(session)) {
                session.simulated = true;
                session.simulationReason = "底座直播 url_type="
                        + (session.whepUrlType == null ? "unknown" : session.whepUrlType)
                        + " 被 SDK 解析为 provider_type=0，无法建立 RTC 通道，ArSeiInfo/FovSeiInfo 不会回调；"
                        + "当前按 OSD 遥测派生相机姿态与位置，以 ~30Hz 生成模拟 SEI（演示用途）";
                log.warn("LiveModule.start 失败（{}），已回退 startWithURL，url_type={}；SEI 将使用模拟数据",
                        primaryError, session.whepUrlType);
                return false;
            }
            throw new SeiException("开启直播失败：" + primaryError
                    + "（当前底座为 SRS/WHEP，SDK 内部直播通道不可用）");
        }
        return true;
    }

    private boolean tryStartWithUrl(Session session) {
        CountDownLatch latch = new CountDownLatch(1);
        AtomicReference<FlightHubError> errorRef = new AtomicReference<>();
        AtomicReference<LiveStreamStartResult> resultRef = new AtomicReference<>();
        try {
            session.live.startWithURL((error, result) -> {
                errorRef.set(error);
                resultRef.set(result);
                latch.countDown();
            });
        } catch (RuntimeException error) {
            log.warn("startWithURL 调用异常：{}", describeThrowable(error));
            return false;
        }
        try {
            if (!latch.await(LIVE_START_WAIT_MS, TimeUnit.MILLISECONDS)) {
                log.warn("startWithURL 等待超时");
                return false;
            }
        } catch (InterruptedException error) {
            Thread.currentThread().interrupt();
            return false;
        }
        FlightHubError error = errorRef.get();
        LiveStreamStartResult result = resultRef.get();
        if (error != null && !error.isSuccess()) {
            log.warn("startWithURL 失败：{}", describe(error));
            return false;
        }
        if (result == null) {
            log.warn("startWithURL 未返回拉流地址");
            return false;
        }
        session.whepUrl = result.getUrl();
        session.whepUrlType = result.getUrlType();
        return true;
    }

    private void subscribeSei(Session session) {
        session.arListenId = session.live.subscribeArSeiInfo(ar -> {
            if (session != this.session) {
                return;
            }
            if (session.simulated) {
                // 真实 AR 回调到达说明 RTC 通道其实可用，立刻停掉模拟，避免真假数据混流。
                session.simulated = false;
                session.simulationReason = null;
                stopSimulation();
                log.info("收到真实 ArSeiInfo，停止模拟 SEI：drone={}", session.droneSn);
            }
            session.arFrames.incrementAndGet();
            session.latestAr = arMap(session, ar);
            emitSei(session);
        });
        session.fovListenId = session.live.subscribeFovSeiInfo(fov -> {
            if (session != this.session) {
                return;
            }
            session.fovFrames.incrementAndGet();
            session.latestFov = fovMap(session, fov);
            if (session.latestAr.isEmpty()) {
                emitSei(session);
            }
        });
    }

    private void emitSei(Session session) {
        long now = System.currentTimeMillis();
        if (now - session.lastEmitAt < EMIT_INTERVAL_MS) {
            return;
        }
        session.lastEmitAt = now;

        boolean simulated = session.simulated;
        Map<String, Object> data = new LinkedHashMap<>(session.latestAr);
        data.putAll(session.latestFov);
        data.put("simulated", simulated);
        Map<String, Object> payload = new LinkedHashMap<>();
        payload.put("type", "sei");
        payload.put("ts", now);
        payload.put("droneSn", session.droneSn);
        payload.put("dockSn", session.dockSn);
        payload.put("simulated", simulated);
        payload.put("source", simulated ? "osd-simulation" : "live");
        payload.put("data", data);
        broadcaster.broadcast(payload);
    }

    private Map<String, Object> arMap(Session session, ArSeiInfo ar) {
        return positionMap(session, ar.getCameraYaw(), ar.getCameraPitch(), ar.getCameraRoll(),
                ar.getCameraPosX(), ar.getCameraPosY(), ar.getCameraPosZ(),
                ar.getLatitude(), ar.getLongitude(), ar.getGndOriginZ(), ar.getAltitude());
    }

    /** 真实 SEI 与模拟 SEI 共用同一套输出结构，前端无需区分数据来源。 */
    private Map<String, Object> positionMap(Session session,
            double cameraYaw, double cameraPitch, double cameraRoll,
            int cameraPosX, int cameraPosY, int cameraPosZ,
            int seiLatitude, int seiLongitude, int gndOriginZ, int altitude) {
        double altitudeM = altitude / 1000D;
        double northM = cameraPosX / 1000D;
        double eastM = cameraPosY / 1000D;

        Map<String, Object> map = new LinkedHashMap<>();
        map.put("cameraYaw", round(cameraYaw));
        map.put("cameraPitch", round(cameraPitch));
        map.put("cameraRoll", round(cameraRoll));
        map.put("cameraPosX", cameraPosX);
        map.put("cameraPosY", cameraPosY);
        map.put("cameraPosZ", cameraPosZ);
        map.put("altitude", altitude);
        map.put("gndOriginZ", gndOriginZ);
        map.put("seiLatitude", seiLatitude);
        map.put("seiLongitude", seiLongitude);
        map.put("northOffsetM", round(northM));
        map.put("eastOffsetM", round(eastM));

        Double dockLat = session.dockLat;
        Double dockLng = session.dockLng;
        double dockHeight = session.dockHeight == null ? 0D : session.dockHeight;
        if (dockLat != null && dockLng != null && isNonZero(dockLat, dockLng)) {
            double latRad = Math.toRadians(dockLat);
            double lat = dockLat + (northM / EARTH_RADIUS_M) * (180D / Math.PI);
            double lng = dockLng
                    + (eastM / (EARTH_RADIUS_M * Math.cos(latRad))) * (180D / Math.PI);
            map.put("cameraLat", round(lat));
            map.put("cameraLng", round(lng));
            map.put("cameraHeight", round(dockHeight + altitudeM));
            map.put("origin", "dock");
        } else if (session.droneLat != null && session.droneLng != null) {
            map.put("cameraLat", round(session.droneLat));
            map.put("cameraLng", round(session.droneLng));
            map.put("cameraHeight", round(session.droneHeight == null ? altitudeM : session.droneHeight));
            map.put("origin", "aircraft");
        }
        return map;
    }

    private Map<String, Object> fovMap(Session session, FovSeiInfo fov) {
        return fovMap(session, fov.getFovHorizontal(), fov.getFovVertical(), fov.getCurActualFocalLength());
    }

    private Map<String, Object> fovMap(Session session, long h, long v, long focal) {
        double hDeg = 0D;
        double vDeg = 0D;
        if (focal > 0 && h > 0) {
            hDeg = Math.toDegrees(2D * Math.atan(h / (2D * focal)));
        }
        if (focal > 0 && v > 0) {
            vDeg = Math.toDegrees(2D * Math.atan(v / (2D * focal)));
        }
        session.hFovDeg = hDeg;
        session.vFovDeg = vDeg;

        Map<String, Object> map = new LinkedHashMap<>();
        map.put("fovHorizontalUm", h);
        map.put("fovVerticalUm", v);
        map.put("focalLengthUm", focal);
        map.put("hFovDeg", round(hDeg));
        map.put("vFovDeg", round(vDeg));
        return map;
    }

    // ------------------------------------------------------------------
    // 模拟 SEI（底座 RTC 通道不可用时的降级方案）
    // ------------------------------------------------------------------

    private void startSimulation(Session current) {
        stopSimulation();
        current.simulated = true;
        simulation = Executors.newSingleThreadScheduledExecutor(runnable -> {
            Thread thread = new Thread(runnable, "sei-simulation");
            thread.setDaemon(true);
            return thread;
        });
        log.info("启动模拟 SEI：drone={} origin={}",
                current.droneSn, isNonZero(current.dockLat, current.dockLng) ? "dock" : "aircraft");
        simulation.scheduleAtFixedRate(() -> simulationTick(current),
                0, SIMULATION_INTERVAL_MS, TimeUnit.MILLISECONDS);
    }

    private void stopSimulation() {
        ScheduledExecutorService executor = simulation;
        simulation = null;
        if (executor != null) {
            executor.shutdownNow();
        }
    }

    /**
     * 用最近一次 OSD 的经纬高与姿态（云台优先，缺失时回退到飞机姿态）拼出一帧与
     * ArSeiInfo 同形状的数据。数据本身是真实遥测，但"帧级 SEI"这一形态是模拟的，
     * 因此输出必须带 simulated 标记。
     */
    private void simulationTick(Session current) {
        if (current != this.session || !current.simulated) {
            return;
        }
        try {
            refreshPositions(current);
            DeviceSdkService.RawTelemetry raw = deviceSdkService.rawTelemetry(current.droneSn);
            if (raw == null) {
                return;
            }
            Double droneLat = raw.latitude() != null ? raw.latitude() : current.droneLat;
            Double droneLng = raw.longitude() != null ? raw.longitude() : current.droneLng;
            Double droneHeight = raw.height() != null ? raw.height() : current.droneHeight;
            if (droneLat == null || droneLng == null) {
                return;
            }

            boolean dockOrigin = isNonZero(current.dockLat, current.dockLng);
            double northM = 0D;
            double eastM = 0D;
            if (dockOrigin) {
                double latRad = Math.toRadians(current.dockLat);
                northM = (droneLat - current.dockLat) * (Math.PI / 180D) * EARTH_RADIUS_M;
                eastM = (droneLng - current.dockLng) * (Math.PI / 180D) * EARTH_RADIUS_M
                        * Math.cos(latRad);
            }
            // DroneOsd 的 height 是相对起飞点高度（机场 OSD 的 height 则是机场海拔），
            // 正好对应 SEI 的 altitude（相对 GND 原点），不要拿两者相减。
            double altitudeM;
            if (raw.height() != null) {
                altitudeM = raw.height();
            } else {
                altitudeM = droneHeight == null ? 0D : droneHeight;
            }

            double yaw;
            double pitch;
            double roll;
            DeviceSdkService.GimbalAttitude gimbal = raw.gimbal(
                    current.liveInfo == null ? null : current.liveInfo.getPayloadIndex());
            if (gimbal != null) {
                yaw = gimbal.yaw();
                pitch = gimbal.pitch();
                roll = gimbal.roll();
            } else {
                yaw = raw.attitudeHead() == null ? 0D : raw.attitudeHead();
                pitch = raw.attitudePitch() == null ? 0D : raw.attitudePitch();
                roll = raw.attitudeRoll() == null ? 0D : raw.attitudeRoll();
            }

            int posX = (int) Math.round(northM * 1000D);
            int posY = (int) Math.round(eastM * 1000D);
            int altitudeMm = (int) Math.round(altitudeM * 1000D);
            int gndOriginZ = current.dockHeight == null
                    ? 0
                    : (int) Math.round(current.dockHeight * 1000D);
            // ArSeiInfo 的经纬度是 int 定点，这里按 1e7 缩放保持同量级（前端不使用该字段）。
            int seiLat = (int) Math.round(droneLat * 1e7);
            int seiLng = (int) Math.round(droneLng * 1e7);

            current.latestAr = positionMap(current, yaw, pitch, roll,
                    posX, posY, altitudeMm, seiLat, seiLng, gndOriginZ, altitudeMm);
            current.latestFov = fovMap(current,
                    SIM_FOV_HORIZONTAL_UM, SIM_FOV_VERTICAL_UM, SIM_FOCAL_LENGTH_UM);
            current.arFrames.incrementAndGet();
            current.fovFrames.incrementAndGet();
            emitSei(current);
        } catch (RuntimeException error) {
            log.debug("生成模拟 SEI 失败：{}", error.getMessage());
        }
    }

    // ------------------------------------------------------------------
    // 频率统计与 OSD 广播
    // ------------------------------------------------------------------

    private void startScheduler() {
        stopScheduler();
        scheduler = Executors.newSingleThreadScheduledExecutor(runnable -> {
            Thread thread = new Thread(runnable, "sei-osd-stats");
            thread.setDaemon(true);
            return thread;
        });
        scheduler.scheduleAtFixedRate(this::statsTick, 1, 1, TimeUnit.SECONDS);
    }

    private void stopScheduler() {
        ScheduledExecutorService executor = scheduler;
        scheduler = null;
        if (executor != null) {
            executor.shutdownNow();
        }
    }

    private void statsTick() {
        Session current = session;
        if (current == null) {
            return;
        }
        try {
            long ar = current.arFrames.get();
            long fov = current.fovFrames.get();
            current.arHz = ar - current.lastArFrames;
            current.fovHz = fov - current.lastFovFrames;
            current.lastArFrames = ar;
            current.lastFovFrames = fov;

            refreshPositions(current);

            int osdChanges = sampleOsdChanges(current.droneSn);
            Map<String, Object> stats = new LinkedHashMap<>();
            stats.put("type", "stats");
            stats.put("ts", System.currentTimeMillis());
            stats.put("arHz", round(current.arHz));
            stats.put("fovHz", round(current.fovHz));
            stats.put("arFrames", ar);
            stats.put("fovFrames", fov);
            stats.put("osdFieldChanges", osdChanges);
            stats.put("seiClients", broadcaster.clientCount());
            stats.put("simulated", current.simulated);
            stats.put("simulationReason", current.simulationReason);
            broadcaster.broadcast(stats);

            // OSD 与设备侧 0.5Hz 上报对齐，约 2 秒一更；统计消息仍保持 1 秒一次。
            statsTicks += 1;
            if (statsTicks % OSD_BROADCAST_TICKS != 0) {
                return;
            }
            Map<String, Object> osd = new LinkedHashMap<>();
            osd.put("type", "osd");
            osd.put("ts", System.currentTimeMillis());
            osd.put("osdFieldChanges", osdChanges);
            fillOsd(osd, current.droneSn);
            broadcaster.broadcast(osd);
        } catch (RuntimeException error) {
            log.debug("SEI/OSD 统计失败：{}", error.getMessage());
        }
    }

    private int sampleOsdChanges(String droneSn) {
        try {
            OsdChangePage page = deviceSdkService.osdChanges(droneSn, osdSeq, 500);
            osdSeq = page.latestSeq();
            return page.items() == null ? 0 : page.items().size();
        } catch (RuntimeException error) {
            return 0;
        }
    }

    private void refreshPositions(Session current) {
        Map<String, DeviceSnapshot> snapshots = deviceSdkService.snapshotsBySn();
        DeviceSnapshot droneDevice = snapshots.get(current.droneSn);
        if (droneDevice != null) {
            current.droneLat = droneDevice.latitude();
            current.droneLng = droneDevice.longitude();
            current.droneHeight = droneDevice.height();
        }
        DeviceSnapshot dockDevice = snapshots.get(current.dockSn);
        if (dockDevice != null) {
            current.dockLat = dockDevice.latitude();
            current.dockLng = dockDevice.longitude();
            current.dockHeight = dockDevice.height();
        }
    }

    private void fillOsd(Map<String, Object> payload, String droneSn) {
        DeviceSnapshot droneDevice = deviceSdkService.snapshotsBySn().get(droneSn);
        if (droneDevice == null) {
            return;
        }
        payload.put("droneSn", droneSn);
        payload.put("dockSn", droneDevice.parentSn());
        payload.put("aircraft", position(droneDevice));

        DeviceSnapshot dockDevice = droneDevice.parentSn() == null
                ? null
                : deviceSdkService.snapshotsBySn().get(droneDevice.parentSn());
        payload.put("dock", position(dockDevice));

        payload.put("fields", fields(droneSn));
        if (dockDevice != null) {
            payload.put("dockFields", fields(dockDevice.sn()));
        }
    }

    private List<Map<String, Object>> fields(String sn) {
        try {
            OsdSnapshotView snapshot = deviceSdkService.osd(sn);
            List<Map<String, Object>> list = new ArrayList<>();
            for (OsdFieldView field : snapshot.fields()) {
                Map<String, Object> item = new LinkedHashMap<>();
                item.put("key", field.key());
                item.put("label", field.label());
                item.put("value", field.value());
                item.put("unit", field.unit());
                item.put("source", field.source());
                item.put("updatedAt", field.updatedAt());
                list.add(item);
            }
            return list;
        } catch (RuntimeException error) {
            return List.of();
        }
    }

    private static Map<String, Object> position(DeviceSnapshot snapshot) {
        if (snapshot == null) {
            return Map.of();
        }
        Map<String, Object> map = new LinkedHashMap<>();
        map.put("sn", snapshot.sn());
        map.put("name", snapshot.name());
        map.put("online", snapshot.online());
        map.put("latitude", snapshot.latitude());
        map.put("longitude", snapshot.longitude());
        map.put("height", snapshot.height());
        return map;
    }

    private void broadcastStatus() {
        Map<String, Object> payload = new LinkedHashMap<>();
        SeiStatusView view = status();
        payload.put("type", "status");
        payload.put("ts", System.currentTimeMillis());
        payload.put("active", view.active());
        payload.put("droneSn", view.droneSn());
        payload.put("dockSn", view.dockSn());
        payload.put("payloadIndex", view.payloadIndex());
        payload.put("videoId", view.videoId());
        payload.put("startedAt", view.startedAt());
        payload.put("error", view.error());
        payload.put("simulated", view.simulated());
        payload.put("simulationReason", view.simulationReason());
        broadcaster.broadcast(payload);
    }

    private static boolean isNonZero(Double lat, Double lng) {
        return lat != null && lng != null && (Math.abs(lat) > 1e-9 || Math.abs(lng) > 1e-9);
    }

    private static double round(double value) {
        if (!Double.isFinite(value)) {
            return 0D;
        }
        return Math.round(value * 1_000_000D) / 1_000_000D;
    }

    private static String describe(FlightHubError error) {
        StringBuilder builder = new StringBuilder();
        builder.append(error.getErrorCode());
        if (error.getServerCode() != 0) {
            builder.append(" / server=").append(error.getServerCode());
        }
        if (error.getHttpCode() != 0) {
            builder.append(" / http=").append(error.getHttpCode());
        }
        if (error.getServerMessage() != null && !error.getServerMessage().isBlank()) {
            builder.append(" / ").append(error.getServerMessage());
        }
        return builder.toString();
    }

    private static String describeThrowable(Throwable error) {
        String message = error.getMessage();
        return message == null || message.isBlank() ? error.getClass().getSimpleName() : message;
    }

    @PreDestroy
    public void shutdown() {
        synchronized (lock) {
            stopLocked();
        }
    }

    private static final class Session {
        private final String droneSn;
        private final String dockSn;
        private final Drone drone;
        private final AtomicLong arFrames = new AtomicLong();
        private final AtomicLong fovFrames = new AtomicLong();

        private volatile LiveInfo liveInfo;
        private volatile LiveModule live;
        private volatile String whepUrl;
        private volatile String whepUrlType;
        private volatile int arListenId = -1;
        private volatile int fovListenId = -1;
        private volatile int rangeListenId = -1;
        private volatile long startedAt;
        private volatile long lastEmitAt;
        private volatile long lastArFrames;
        private volatile long lastFovFrames;
        private volatile double arHz;
        private volatile double fovHz;
        private volatile double hFovDeg;
        private volatile double vFovDeg;
        private volatile Map<String, Object> latestAr = Map.of();
        private volatile Map<String, Object> latestFov = Map.of();
        private volatile boolean simulated;
        private volatile String simulationReason;

        private volatile Double dockLat;
        private volatile Double dockLng;
        private volatile Double dockHeight;
        private volatile Double droneLat;
        private volatile Double droneLng;
        private volatile Double droneHeight;

        private Session(String droneSn, String dockSn, Drone drone) {
            this.droneSn = droneSn;
            this.dockSn = dockSn;
            this.drone = drone;
        }
    }

    /** SEI 接入状态。 */
    public record SeiStatusView(
            boolean active,
            String droneSn,
            String dockSn,
            String payloadIndex,
            String videoId,
            long startedAt,
            long arFrames,
            long fovFrames,
            double arHz,
            double fovHz,
            int subscribers,
            String error,
            boolean simulated,
            String simulationReason
    ) {
    }

    /** SEI 业务异常，映射为 HTTP 502。 */
    public static class SeiException extends RuntimeException {
        public SeiException(String message) {
            super(message);
        }
    }
}
