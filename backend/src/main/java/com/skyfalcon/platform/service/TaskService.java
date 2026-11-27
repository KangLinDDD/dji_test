package com.skyfalcon.platform.service;

import com.dji.flighthubsdk.FlightHubCallback;
import com.dji.flighthubsdk.FlightHubSDK;
import com.dji.flighthubsdk.bean.CreateTaskReq;
import com.dji.flighthubsdk.bean.CreateTaskResp;
import com.dji.flighthubsdk.bean.FlightHubError;
import com.dji.flighthubsdk.bean.FlightTaskListParams;
import com.dji.flighthubsdk.bean.FlightTaskListResult;
import com.dji.flighthubsdk.bean.PaginationInfo;
import com.dji.flighthubsdk.bean.TaskDetail;
import com.dji.flighthubsdk.core.Drone;
import com.dji.flighthubsdk.core.FlightTaskControlModule;
import com.dji.flighthubsdk.core.FlightTaskModule;
import com.dji.flighthubsdk.core.Workspace;
import com.skyfalcon.platform.model.DeviceSnapshot;
import com.skyfalcon.platform.model.TaskCreateResultView;
import com.skyfalcon.platform.model.TaskPage;
import com.skyfalcon.platform.model.TaskView;
import java.util.ArrayList;
import java.util.List;
import java.util.NoSuchElementException;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicReference;
import java.util.function.BiConsumer;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Service;

/**
 * 任务管理：封装 {@link FlightTaskModule} 的列表 / 详情 / 创建 / 删除，以及飞机级
 * {@link FlightTaskControlModule} 的暂停与恢复。
 *
 * <p>暂停/恢复必须通过飞机实例下发（SDK 约束），这里先由任务详情定位执行任务的机场，
 * 再按设备拓扑找到其挂载的飞机；只有在找不到飞机时才回退到任务状态编排接口。
 */
@Service
public class TaskService {

    private static final Logger log = LoggerFactory.getLogger(TaskService.class);
    private static final long CALL_TIMEOUT_MS = 15_000L;

    /** 任务状态编排码：3=暂停，2=恢复，4=终止。 */
    private static final int STATUS_RUNNING = 2;
    private static final int STATUS_PAUSED = 3;

    private final DeviceSdkService deviceSdkService;

    public TaskService(DeviceSdkService deviceSdkService) {
        this.deviceSdkService = deviceSdkService;
    }

    // ------------------------------------------------------------------
    // 查询
    // ------------------------------------------------------------------

    public TaskPage list(int page, int pageSize, Integer status, String name) {
        int safePage = Math.max(1, page);
        int safeSize = Math.max(1, Math.min(100, pageSize));

        FlightTaskListParams params = new FlightTaskListParams();
        params.setPage(safePage);
        params.setPageSize(safeSize);
        if (status != null) {
            params.setStatus(List.of(status));
        }
        if (name != null && !name.isBlank()) {
            params.setName(name.trim());
        }

        CallResult<FlightTaskListResult> result = invokeTask(
                (module, callback) -> module.getFlightTaskList(params, callback::accept));
        if (!result.ok()) {
            throw new TaskException("获取任务列表失败：" + result.error());
        }

        FlightTaskListResult listResult = result.value();
        List<TaskView> items = new ArrayList<>();
        List<TaskDetail> raw = listResult.getList();
        if (raw != null) {
            for (TaskDetail detail : raw) {
                items.add(toView(detail));
            }
        }
        PaginationInfo pagination = listResult.getPagination();
        int total = pagination == null ? items.size() : pagination.getTotal();
        int pageNo = pagination == null ? safePage : pagination.getPage();
        int size = pagination == null ? safeSize : pagination.getPageSize();
        return new TaskPage(pageNo, size, total, List.copyOf(items));
    }

    public TaskView detail(String uuid) {
        TaskDetail detail = requireDetail(uuid);
        return toView(detail);
    }

    // ------------------------------------------------------------------
    // 创建 / 删除
    // ------------------------------------------------------------------

    public TaskCreateResultView create(CreateTaskCommand command) {
        if (command == null) {
            throw new IllegalArgumentException("任务参数不能为空");
        }
        String sn = trimToNull(command.sn());
        if (sn == null) {
            throw new IllegalArgumentException("请选择执行任务的机场");
        }
        String waylineUuid = trimToNull(command.waylineUuid());
        if (waylineUuid == null) {
            throw new IllegalArgumentException("请选择航线");
        }

        int taskType = command.taskType() == null ? 1 : command.taskType();
        if (taskType != 1 && taskType != 2) {
            throw new IllegalArgumentException("任务类型仅支持 1（立即执行）或 2（按时间窗执行一次）");
        }
        Long beginAt = command.beginAt();
        Long endAt = command.endAt();
        if (taskType == 2) {
            if (beginAt == null || endAt == null) {
                throw new IllegalArgumentException("按时间窗执行需要填写开始与结束时间");
            }
            if (beginAt >= endAt) {
                throw new IllegalArgumentException("开始时间必须早于结束时间");
            }
        } else {
            beginAt = null;
            endAt = null;
        }

        double rthAltitude = command.rthAltitude() == null ? 100D : command.rthAltitude();
        if (rthAltitude <= 0 || rthAltitude > 1500) {
            throw new IllegalArgumentException("返航高度需在 1~1500 米之间");
        }
        int minBattery = command.minBatteryCapacity() == null ? 20 : command.minBatteryCapacity();
        if (minBattery < 0 || minBattery > 100) {
            throw new IllegalArgumentException("最低电量百分比需在 0~100 之间");
        }

        CreateTaskReq req = new CreateTaskReq();
        req.setName(trimToNull(command.name()) == null ? defaultTaskName() : command.name().trim());
        req.setSn(sn);
        req.setWaylineUuid(waylineUuid);
        req.setTaskType(taskType);
        req.setTimeZone(trimToNull(command.timeZone()) == null ? "Asia/Shanghai" : command.timeZone().trim());
        // 网关要求 begin_at / end_at 为 Unix 秒级时间戳；传毫秒会被判为
        // 「task begin or end time exceeds four digit year number」而创建失败。
        req.setBeginAt(beginAt == null ? null : beginAt / 1000L);
        req.setEndAt(endAt == null ? null : endAt / 1000L);
        // 注意：不要设置 landingDockSn。机场任务（sn=机场 SN）携带非空
        // landing_dock_sn 时网关直接返回 200101 param is invalid，留空即可。
        req.setRthAltitude(rthAltitude);
        req.setRthMode(command.rthMode() == null ? 0 : command.rthMode());
        req.setMinBatteryCapacity(minBattery);
        req.setDeviceType(command.deviceType() == null ? 0 : command.deviceType());
        req.setOutOfControlActionInFlight(
                command.outOfControlActionInFlight() == null ? 1 : command.outOfControlActionInFlight());
        req.setWaylinePrecisionType(
                command.waylinePrecisionType() == null ? 0 : command.waylinePrecisionType());
        req.setBreakPointResume(Boolean.TRUE.equals(command.breakPointResume()));

        CallResult<CreateTaskResp> result = invokeTask(
                (module, callback) -> module.createFlightTask(req, callback::accept));
        if (!result.ok()) {
            throw new TaskException("创建任务失败：" + result.error());
        }
        CreateTaskResp resp = result.value();
        List<Integer> codes = resp.getWaylineValidityCheckCodes() == null
                ? List.of()
                : List.copyOf(resp.getWaylineValidityCheckCodes());
        log.info("已创建任务 {}（类型 {}，机场 {}，航线 {}）", resp.getUuid(), taskType, sn, waylineUuid);
        return new TaskCreateResultView(resp.getUuid(), codes);
    }

    public void delete(String uuid) {
        requireUuid(uuid);
        String error = invokeTaskVoid((module, callback) -> module.deleteFlightTask(uuid, callback));
        if (error != null) {
            throw new TaskException("删除任务失败：" + error);
        }
        log.info("已删除任务 {}", uuid);
    }

    // ------------------------------------------------------------------
    // 暂停 / 恢复
    // ------------------------------------------------------------------

    public void pause(String uuid) {
        control(uuid, true);
    }

    public void resume(String uuid) {
        control(uuid, false);
    }

    private void control(String uuid, boolean pause) {
        requireUuid(uuid);
        TaskDetail detail = requireDetail(uuid);
        int status = detail.getStatus();
        if (pause && status == STATUS_PAUSED) {
            return;
        }
        if (!pause && status == STATUS_RUNNING) {
            return;
        }

        String dockSn = trimToNull(detail.getLandingDockSn());
        if (dockSn == null) {
            dockSn = trimToNull(detail.getSn());
        }
        DroneHandle handle = findDroneForDock(dockSn);
        if (handle != null) {
            FlightTaskControlModule controlModule = handle.drone().getFlightTaskControlModule();
            if (controlModule != null) {
                String error = invokeControl(
                        pause ? controlModule::pause : controlModule::resume);
                if (error == null) {
                    log.info("已{}任务 {}（飞机 {}）", pause ? "暂停" : "恢复", uuid, handle.sn());
                    return;
                }
                log.warn("飞机级{}失败，回退到状态编排：{}", pause ? "暂停" : "恢复", error);
            } else {
                log.warn("飞机 {} 的任务控制模块不可用，回退到状态编排", handle.sn());
            }
        } else {
            log.warn("未找到机场 {} 下挂载的飞机，回退到状态编排", dockSn);
        }

        int target = pause ? STATUS_PAUSED : STATUS_RUNNING;
        String fallbackError = invokeTaskVoid(
                (module, callback) -> module.updateFlightTaskStatus(uuid, target, callback));
        if (fallbackError != null) {
            throw new TaskException((pause ? "暂停" : "恢复") + "任务失败：" + fallbackError);
        }
        log.info("已通过状态编排{}任务 {}（status={}）", pause ? "暂停" : "恢复", uuid, target);
    }

    private DroneHandle findDroneForDock(String dockSn) {
        if (dockSn == null || dockSn.isBlank()) {
            return null;
        }
        for (DeviceSnapshot snapshot : deviceSdkService.snapshots()) {
            if (dockSn.equals(snapshot.parentSn())) {
                Drone drone = deviceSdkService.drone(snapshot.sn());
                if (drone != null) {
                    return new DroneHandle(snapshot.sn(), drone);
                }
            }
        }
        return null;
    }

    private record DroneHandle(String sn, Drone drone) {
    }

    // ------------------------------------------------------------------
    // SDK 异步调用包装
    // ------------------------------------------------------------------

    private TaskDetail requireDetail(String uuid) {
        requireUuid(uuid);
        CallResult<TaskDetail> result = invokeTask(
                (module, callback) -> module.getFlightTaskDetail(uuid, callback::accept));
        if (!result.ok()) {
            if (result.error() != null && result.error().contains("NOT_FOUND")) {
                throw new NoSuchElementException("任务不存在：" + uuid);
            }
            throw new TaskException("获取任务详情失败：" + result.error());
        }
        return result.value();
    }

    private static void requireUuid(String uuid) {
        if (uuid == null || uuid.isBlank()) {
            throw new NoSuchElementException("任务标识不能为空");
        }
    }

    private static TaskView toView(TaskDetail detail) {
        return new TaskView(
                detail.getUuid(),
                detail.getName(),
                detail.getTaskType(),
                detail.getStatus(),
                detail.getSn(),
                detail.getLandingDockSn(),
                detail.getWaylineUuid(),
                detail.getBeginAt(),
                detail.getEndAt(),
                detail.getRunAt(),
                detail.getCompletedAt(),
                detail.getCreatedAt(),
                detail.getUpdatedAt(),
                detail.getCurrentWaypointIndex(),
                detail.getTotalWaypoints(),
                detail.getWaylineDuration(),
                detail.getMediaUploadStatus(),
                detail.isBreakPointResume(),
                detail.getTimeZone(),
                detail.getDeviceType(),
                detail.getRthAltitude(),
                detail.getRthMode(),
                detail.getMinBatteryCapacity(),
                detail.getTags() == null ? List.of() : List.copyOf(detail.getTags()));
    }

    private record CallResult<T>(T value, String error) {
        boolean ok() {
            return value != null;
        }
    }

    @FunctionalInterface
    private interface TaskAction<T> {
        void start(FlightTaskModule module, BiConsumer<FlightHubError, T> callback);
    }

    @FunctionalInterface
    private interface TaskVoidAction {
        void start(FlightTaskModule module, FlightHubCallback.ResultCallbackWithError callback);
    }

    private <T> CallResult<T> invokeTask(TaskAction<T> action) {
        Workspace workspace = FlightHubSDK.getWorkspaceInstance();
        if (workspace == null) {
            return new CallResult<>(null, "SDK 尚未就绪");
        }
        FlightTaskModule module = workspace.getFlightTaskModule();
        if (module == null) {
            return new CallResult<>(null, "任务模块不可用");
        }

        CountDownLatch latch = new CountDownLatch(1);
        AtomicReference<T> dataRef = new AtomicReference<>();
        AtomicReference<String> errorRef = new AtomicReference<>();

        try {
            action.start(module, (error, data) -> {
                if (error != null && !error.isSuccess()) {
                    errorRef.set(describe(error));
                } else {
                    dataRef.set(data);
                }
                latch.countDown();
            });
        } catch (Throwable error) {
            log.warn("调用任务 SDK 失败", error);
            return new CallResult<>(null, describeThrowable(error));
        }

        if (!await(latch)) {
            return new CallResult<>(null, "SDK 调用超时");
        }
        String error = errorRef.get();
        if (error != null) {
            return new CallResult<>(null, error);
        }
        T value = dataRef.get();
        return value == null ? new CallResult<>(null, "SDK 未返回结果") : new CallResult<>(value, null);
    }

    /** 返回 null 表示成功，否则为错误描述。 */
    private String invokeTaskVoid(TaskVoidAction action) {
        Workspace workspace = FlightHubSDK.getWorkspaceInstance();
        if (workspace == null) {
            return "SDK 尚未就绪";
        }
        FlightTaskModule module = workspace.getFlightTaskModule();
        if (module == null) {
            return "任务模块不可用";
        }

        CountDownLatch latch = new CountDownLatch(1);
        AtomicReference<String> errorRef = new AtomicReference<>();
        try {
            action.start(module, error -> {
                if (error != null && !error.isSuccess()) {
                    errorRef.set(describe(error));
                }
                latch.countDown();
            });
        } catch (Throwable error) {
            log.warn("调用任务 SDK 失败", error);
            return describeThrowable(error);
        }
        if (!await(latch)) {
            return "SDK 调用超时";
        }
        return errorRef.get();
    }

    @FunctionalInterface
    private interface ControlAction {
        void start(FlightHubCallback.ResultCallbackWithError callback);
    }

    /** 返回 null 表示成功，否则为错误描述。 */
    private String invokeControl(ControlAction action) {
        CountDownLatch latch = new CountDownLatch(1);
        AtomicReference<String> errorRef = new AtomicReference<>();
        try {
            action.start(error -> {
                if (error != null && !error.isSuccess()) {
                    errorRef.set(describe(error));
                }
                latch.countDown();
            });
        } catch (Throwable error) {
            log.warn("调用任务控制 SDK 失败", error);
            return describeThrowable(error);
        }
        if (!await(latch)) {
            return "SDK 调用超时";
        }
        return errorRef.get();
    }

    private static boolean await(CountDownLatch latch) {
        try {
            return latch.await(CALL_TIMEOUT_MS, TimeUnit.MILLISECONDS);
        } catch (InterruptedException error) {
            Thread.currentThread().interrupt();
            return false;
        }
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

    private static String trimToNull(String value) {
        if (value == null) return null;
        String trimmed = value.trim();
        return trimmed.isEmpty() ? null : trimmed;
    }

    private static String defaultTaskName() {
        return "任务 " + java.time.LocalDateTime.now()
                .format(java.time.format.DateTimeFormatter.ofPattern("MM-dd HH:mm"));
    }

    /** 创建任务命令。 */
    public record CreateTaskCommand(
            String name,
            String sn,
            String landingDockSn,
            String waylineUuid,
            Integer taskType,
            Long beginAt,
            Long endAt,
            String timeZone,
            Double rthAltitude,
            Integer rthMode,
            Integer minBatteryCapacity,
            Integer deviceType,
            Integer outOfControlActionInFlight,
            Integer waylinePrecisionType,
            Boolean breakPointResume
    ) {
    }

    /** 任务业务异常，映射为 HTTP 502。 */
    public static class TaskException extends RuntimeException {
        public TaskException(String message) {
            super(message);
        }
    }
}
