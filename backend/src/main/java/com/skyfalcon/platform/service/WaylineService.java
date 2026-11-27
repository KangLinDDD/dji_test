package com.skyfalcon.platform.service;

import com.dji.flighthubsdk.FlightHubSDK;
import com.dji.flighthubsdk.bean.BatchDeleteWaylinesResult;
import com.dji.flighthubsdk.bean.FlightHubError;
import com.dji.flighthubsdk.bean.GetWaylineDetailResult;
import com.dji.flighthubsdk.bean.GetWaylineListParam;
import com.dji.flighthubsdk.bean.GetWaylineListResult;
import com.dji.flighthubsdk.bean.UpdateWaylineResult;
import com.dji.flighthubsdk.bean.WaylineListItemResult;
import com.dji.flighthubsdk.core.WaylineManageModule;
import com.dji.flighthubsdk.core.Workspace;
import com.skyfalcon.platform.model.WaylineDetailView;
import com.skyfalcon.platform.model.WaylineListItemView;
import com.skyfalcon.platform.model.WaylinePage;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.NoSuchElementException;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicReference;
import java.util.function.BiConsumer;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Service;

/**
 * 航线库管理：封装 DJI FlightHub SDK 的 {@link WaylineManageModule}。
 *
 * <p>SDK 的全部接口都是异步回调，这里统一包装为同步调用并设置超时上限，避免 HTTP 线程
 * 无限等待。航线的创建与图形化编辑由前端的 WaylineEditor 组件直接通过 SDK 完成，后端只
 * 负责列表、详情、重命名与批量删除。
 */
@Service
public class WaylineService {

    private static final Logger log = LoggerFactory.getLogger(WaylineService.class);
    private static final long CALL_TIMEOUT_MS = 15_000L;

    /** SDK 同步等待结果；value 与 error 只会有一个非空。 */
    private record CallResult<T>(T value, String error) {
        boolean ok() {
            return value != null;
        }
    }

    /** 把 SDK 的异步调用适配成统一的回调签名。 */
    @FunctionalInterface
    private interface AsyncAction<T> {
        void start(WaylineManageModule module, BiConsumer<FlightHubError, T> callback);
    }

    public WaylinePage list(int page, int pageSize) {
        int safePage = Math.max(1, page);
        int safeSize = Math.max(1, Math.min(200, pageSize));

        GetWaylineListParam param = new GetWaylineListParam();
        param.setPage(safePage);
        param.setPageSize(safeSize);

        CallResult<GetWaylineListResult> result =
                invoke((module, callback) -> module.getWaylineList(param, callback::accept));

        if (!result.ok()) {
            throw new WaylineException("获取航线列表失败：" + result.error());
        }

        GetWaylineListResult listResult = result.value();
        List<WaylineListItemView> items = new ArrayList<>();
        List<WaylineListItemResult> rawItems = listResult.getItems();
        if (rawItems != null) {
            for (WaylineListItemResult item : rawItems) {
                items.add(new WaylineListItemView(
                        item.getWaylineUuid(),
                        item.getWaylineName(),
                        item.getWaylineTypes() == null ? List.of() : List.copyOf(item.getWaylineTypes()),
                        item.getDroneType(),
                        item.getSize(),
                        item.getPayloadTypes() == null ? List.of() : List.copyOf(item.getPayloadTypes()),
                        item.getUpdatedAt(),
                        item.isAiWayline()));
            }
        }
        int total = listResult.getPagination() == null ? items.size() : listResult.getPagination().getTotal();
        int pageNo = listResult.getPagination() == null ? safePage : listResult.getPagination().getPage();
        int size = listResult.getPagination() == null ? safeSize : listResult.getPagination().getPageSize();
        return new WaylinePage(pageNo, size, total, List.copyOf(items));
    }

    public WaylineDetailView detail(String waylineUuid) {
        if (waylineUuid == null || waylineUuid.isBlank()) {
            throw new NoSuchElementException("航线标识不能为空");
        }
        CallResult<GetWaylineDetailResult> result =
                invoke((module, callback) -> module.getWaylineDetail(waylineUuid, callback::accept));

        if (!result.ok()) {
            throw new WaylineException("获取航线详情失败：" + result.error());
        }
        GetWaylineDetailResult detail = result.value();
        return new WaylineDetailView(
                detail.getWaylineUuid(),
                detail.getWaylineName(),
                detail.getMd5(),
                detail.getSuffix(),
                detail.getUpdatedAt(),
                detail.getDeletedAt(),
                copyMap(detail.getEditorWarnings()),
                copyMap(detail.getExecuteWarnings()));
    }

    /** 重命名航线。 */
    public void rename(String waylineUuid, String newName) {
        if (waylineUuid == null || waylineUuid.isBlank()) {
            throw new NoSuchElementException("航线标识不能为空");
        }
        if (newName == null || newName.isBlank()) {
            throw new IllegalArgumentException("航线名称不能为空");
        }
        String trimmed = newName.trim();
        if (trimmed.length() > 100) {
            throw new IllegalArgumentException("航线名称不能超过 100 个字符");
        }
        CallResult<UpdateWaylineResult> result =
                invoke((module, callback) -> module.updateWayline(waylineUuid, trimmed, callback::accept));
        if (!result.ok()) {
            throw new WaylineException("修改航线失败：" + result.error());
        }
        log.info("航线 {} 已重命名为 {}", waylineUuid, trimmed);
    }

    /** 批量删除航线，返回删除条数。 */
    public int delete(List<String> uuids) {
        if (uuids == null || uuids.isEmpty()) {
            throw new IllegalArgumentException("请选择要删除的航线");
        }
        List<String> cleaned = uuids.stream()
                .filter(uuid -> uuid != null && !uuid.isBlank())
                .map(String::trim)
                .toList();
        if (cleaned.isEmpty()) {
            throw new IllegalArgumentException("请选择要删除的航线");
        }
        CallResult<BatchDeleteWaylinesResult> result =
                invoke((module, callback) -> module.batchDeleteWaylines(cleaned, callback::accept));
        if (!result.ok()) {
            throw new WaylineException("删除航线失败：" + result.error());
        }
        log.info("已批量删除航线 {} 条：{}", cleaned.size(), cleaned);
        return cleaned.size();
    }

    // ------------------------------------------------------------------
    // SDK 异步调用包装
    // ------------------------------------------------------------------

    private <T> CallResult<T> invoke(AsyncAction<T> action) {
        Workspace workspace = FlightHubSDK.getWorkspaceInstance();
        if (workspace == null) {
            return new CallResult<>(null, "SDK 尚未就绪");
        }
        WaylineManageModule module = workspace.getWaylineManageModule();
        if (module == null) {
            return new CallResult<>(null, "航线模块不可用");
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
            log.warn("调用航线 SDK 失败", error);
            return new CallResult<>(null, describeThrowable(error));
        }

        try {
            if (!latch.await(CALL_TIMEOUT_MS, TimeUnit.MILLISECONDS)) {
                return new CallResult<>(null, "SDK 调用超时");
            }
        } catch (InterruptedException error) {
            Thread.currentThread().interrupt();
            return new CallResult<>(null, "SDK 调用被中断");
        }

        String error = errorRef.get();
        if (error != null) {
            return new CallResult<>(null, error);
        }
        T value = dataRef.get();
        return value == null ? new CallResult<>(null, "SDK 未返回结果") : new CallResult<>(value, null);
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

    private static Map<String, String> copyMap(Map<String, String> source) {
        return source == null ? Map.of() : Map.copyOf(source);
    }

    /** 航线业务异常，映射为 HTTP 502。 */
    public static class WaylineException extends RuntimeException {
        public WaylineException(String message) {
            super(message);
        }
    }
}
