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
    private static final double EARTH_RADIUS_M = 6_371_393D;

    private final DeviceSdkService deviceSdkService;
    private final TelemetryWebSocketHandler broadcaster;
    private final Object lock = new Object();

    private volatile Session session;
    private volatile String lastError;
    private ScheduledExecutorService scheduler;
    private long osdSeq;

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
                startLive(candidate);
                subscribeSei(candidate);
                candidate.startedAt = System.currentTimeMillis();
                startScheduler();
                lastError = null;
                log.info("SEI 会话已开启：drone={} dock={} payload={} video={}",
                        sn, dockSn, liveInfo.getPayloadIndex(), liveInfo.getVideoId());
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
                    broadcaster.clientCount(), lastError);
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
                lastError);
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

    private void startLive(Session session) {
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
                log.warn("LiveModule.start 失败（{}），已回退 startWithURL，url_type={} url={}",
                        primaryError, session.whepUrlType, session.whepUrl);
                return;
            }
            throw new SeiException("开启直播失败：" + primaryError
                    + "（当前底座为 SRS/WHEP，SDK 内部直播通道不可用）");
        }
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

        Map<String, Object> data = new LinkedHashMap<>(session.latestAr);
        data.putAll(session.latestFov);
        Map<String, Object> payload = new LinkedHashMap<>();
        payload.put("type", "sei");
        payload.put("ts", now);
        payload.put("droneSn", session.droneSn);
        payload.put("dockSn", session.dockSn);
        payload.put("data", data);
        broadcaster.broadcast(payload);
    }

    private Map<String, Object> arMap(Session session, ArSeiInfo ar) {
        double altitudeM = ar.getAltitude() / 1000D;
        double northM = ar.getCameraPosX() / 1000D;
        double eastM = ar.getCameraPosY() / 1000D;

        Map<String, Object> map = new LinkedHashMap<>();
        map.put("cameraYaw", round(ar.getCameraYaw()));
        map.put("cameraPitch", round(ar.getCameraPitch()));
        map.put("cameraRoll", round(ar.getCameraRoll()));
        map.put("cameraPosX", ar.getCameraPosX());
        map.put("cameraPosY", ar.getCameraPosY());
        map.put("cameraPosZ", ar.getCameraPosZ());
        map.put("altitude", ar.getAltitude());
        map.put("gndOriginZ", ar.getGndOriginZ());
        map.put("seiLatitude", ar.getLatitude());
        map.put("seiLongitude", ar.getLongitude());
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
        long h = fov.getFovHorizontal();
        long v = fov.getFovVertical();
        long focal = fov.getCurActualFocalLength();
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
            broadcaster.broadcast(stats);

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
            String error
    ) {
    }

    /** SEI 业务异常，映射为 HTTP 502。 */
    public static class SeiException extends RuntimeException {
        public SeiException(String message) {
            super(message);
        }
    }
}
