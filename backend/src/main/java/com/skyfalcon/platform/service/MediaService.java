package com.skyfalcon.platform.service;

import com.dji.flighthubsdk.bean.FlightHubError;
import com.dji.flighthubsdk.bean.GetMediaFilesDownloadUrlListResults;
import com.dji.flighthubsdk.bean.GetMediaFilesDownloadUrlResults;
import com.dji.flighthubsdk.bean.GetMediaFilesListParams;
import com.dji.flighthubsdk.bean.GetMediaFilesListResults;
import com.dji.flighthubsdk.bean.MediaFileDownloadInfo;
import com.dji.flighthubsdk.bean.MediaFilesListItemExtData;
import com.dji.flighthubsdk.bean.MediaFilesListItemInfoData;
import com.dji.flighthubsdk.core.MediaServiceModule;
import com.dji.flighthubsdk.core.Workspace;
import com.dji.flighthubsdk.value.MediaType;
import com.skyfalcon.platform.model.MediaDownloadView;
import com.skyfalcon.platform.model.MediaFileView;
import com.skyfalcon.platform.model.MediaPage;
import java.util.ArrayList;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Set;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicReference;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Service;

/**
 * 媒体库：通过 SDK MediaServiceModule 读取媒体列表、生成下载地址并批量删除。
 *
 * <p>分页沿用 SDK 的游标语义（startIndex / nextIndex），不转换为页码，避免翻页过程中
 * 新文件插入导致重复或遗漏。
 */
@Service
public class MediaService {

    private static final Logger log = LoggerFactory.getLogger(MediaService.class);
    private static final long LIST_TIMEOUT_MS = 20_000L;
    private static final long URL_TIMEOUT_MS = 20_000L;
    private static final long DELETE_TIMEOUT_MS = 30_000L;
    private static final int MAX_PAGE_SIZE = 100;
    private static final int MAX_DELETE = 100;
    private static final Set<String> IMAGE_SUFFIXES = Set.of(
            "jpg", "jpeg", "png", "dng", "tif", "tiff", "webp", "bmp", "heic");
    private static final Set<String> VIDEO_SUFFIXES = Set.of(
            "mp4", "mov", "mkv", "avi", "m4v", "ts");

    private final DeviceSdkService deviceSdkService;

    public MediaService(DeviceSdkService deviceSdkService) {
        this.deviceSdkService = deviceSdkService;
    }

    public MediaPage list(String deviceSn, String type, int cursor, int pageSize) {
        int start = Math.max(0, cursor);
        int size = Math.min(MAX_PAGE_SIZE, Math.max(1, pageSize));
        List<String> fileTypes = fileTypes(type);

        GetMediaFilesListParams params = new GetMediaFilesListParams();
        params.setStartIndex(start);
        params.setPageSize(size);
        if (deviceSn != null && !deviceSn.isBlank()) {
            params.setDeviceSn(deviceSn.trim());
        }
        if (fileTypes != null) {
            params.setFileTypes(fileTypes);
        }

        CountDownLatch latch = new CountDownLatch(1);
        AtomicReference<FlightHubError> errorRef = new AtomicReference<>();
        AtomicReference<GetMediaFilesListResults> resultRef = new AtomicReference<>();
        try {
            requireMedia().getMediaFilesList(params, (error, result) -> {
                errorRef.set(error);
                resultRef.set(result);
                latch.countDown();
            });
        } catch (RuntimeException error) {
            throw new MediaException("读取媒体列表失败：" + describe(error), error);
        }
        await(latch, LIST_TIMEOUT_MS, "读取媒体列表超时");
        FlightHubError error = errorRef.get();
        if (error != null && !error.isSuccess()) {
            throw new MediaException("读取媒体列表失败：" + describe(error));
        }
        GetMediaFilesListResults result = resultRef.get();
        if (result == null) {
            throw new MediaException("媒体列表未返回结果");
        }

        List<MediaFilesListItemInfoData> raw = result.getList() == null ? List.of() : result.getList();
        List<MediaFileView> items = new ArrayList<>(raw.size());
        for (MediaFilesListItemInfoData item : raw) {
            if (item != null) {
                items.add(toView(item));
            }
        }
        int nextIndex = result.getNextIndex();
        int total = result.getTotal();
        boolean hasMore = !items.isEmpty() && nextIndex > start
                && (total <= 0 || nextIndex < total);
        return new MediaPage(items, start, nextIndex, result.getPageSize(), total, hasMore);
    }

    public MediaDownloadView downloadUrl(long fileId) {
        if (fileId <= 0) {
            throw new IllegalArgumentException("fileId 必须为正整数");
        }
        CountDownLatch latch = new CountDownLatch(1);
        AtomicReference<FlightHubError> errorRef = new AtomicReference<>();
        AtomicReference<GetMediaFilesDownloadUrlResults> resultRef = new AtomicReference<>();
        try {
            requireMedia().getMediaFilesDownloadURL(fileId, (error, result) -> {
                errorRef.set(error);
                resultRef.set(result);
                latch.countDown();
            });
        } catch (RuntimeException error) {
            throw new MediaException("获取下载地址失败：" + describe(error), error);
        }
        await(latch, URL_TIMEOUT_MS, "获取下载地址超时");
        FlightHubError error = errorRef.get();
        if (error != null && !error.isSuccess()) {
            throw new MediaException("获取下载地址失败：" + describe(error));
        }
        GetMediaFilesDownloadUrlResults result = resultRef.get();
        if (result == null || result.getUrl() == null || result.getUrl().isBlank()) {
            throw new MediaException("下载地址为空");
        }
        return new MediaDownloadView(fileId, null, result.getUrl());
    }

    public List<MediaDownloadView> downloadUrls(List<String> objectKeys) {
        if (objectKeys == null || objectKeys.isEmpty()) {
            throw new IllegalArgumentException("至少选择一个媒体文件");
        }
        List<String> keys = new ArrayList<>(new LinkedHashSet<>(objectKeys));
        if (keys.size() > MAX_DELETE) {
            throw new IllegalArgumentException("单次最多下载 " + MAX_DELETE + " 个文件");
        }
        CountDownLatch latch = new CountDownLatch(1);
        AtomicReference<FlightHubError> errorRef = new AtomicReference<>();
        AtomicReference<GetMediaFilesDownloadUrlListResults> resultRef = new AtomicReference<>();
        try {
            requireMedia().getMediaFilesDownloadURL(keys, (error, result) -> {
                errorRef.set(error);
                resultRef.set(result);
                latch.countDown();
            });
        } catch (RuntimeException error) {
            throw new MediaException("批量获取下载地址失败：" + describe(error), error);
        }
        await(latch, URL_TIMEOUT_MS, "批量获取下载地址超时");
        FlightHubError error = errorRef.get();
        if (error != null && !error.isSuccess()) {
            throw new MediaException("批量获取下载地址失败：" + describe(error));
        }
        GetMediaFilesDownloadUrlListResults result = resultRef.get();
        List<MediaFileDownloadInfo> downloads = result == null || result.getList() == null
                ? List.of() : result.getList();
        List<MediaDownloadView> views = new ArrayList<>(downloads.size());
        for (MediaFileDownloadInfo download : downloads) {
            if (download != null) {
                views.add(new MediaDownloadView(null, download.getObjectKey(), download.getUrl()));
            }
        }
        return views;
    }

    public int delete(List<Long> fileIds) {
        if (fileIds == null || fileIds.isEmpty()) {
            throw new IllegalArgumentException("至少选择一个媒体文件");
        }
        Set<Long> unique = new LinkedHashSet<>(fileIds);
        if (unique.size() > MAX_DELETE) {
            throw new IllegalArgumentException("单次最多删除 " + MAX_DELETE + " 个文件");
        }
        for (Long id : unique) {
            if (id == null || id <= 0) {
                throw new IllegalArgumentException("fileId 必须为正整数");
            }
        }
        List<Long> ids = new ArrayList<>(unique);
        CountDownLatch latch = new CountDownLatch(1);
        AtomicReference<FlightHubError> errorRef = new AtomicReference<>();
        try {
            requireMedia().deleteMediaFiles(ids, (error) -> {
                errorRef.set(error);
                latch.countDown();
            });
        } catch (RuntimeException error) {
            throw new MediaException("删除媒体失败：" + describe(error), error);
        }
        await(latch, DELETE_TIMEOUT_MS, "删除媒体超时");
        FlightHubError error = errorRef.get();
        if (error != null && !error.isSuccess()) {
            throw new MediaException("删除媒体失败：" + describe(error));
        }
        log.info("已删除 {} 个媒体文件：{}", ids.size(), ids);
        return ids.size();
    }

    private List<String> fileTypes(String type) {
        if (type == null || type.isBlank() || "all".equalsIgnoreCase(type)) {
            return null;
        }
        // SDK / 服务端 fileTypes 使用 MediaType 数值：2=IMAGE，3=VIDEO
        return switch (type.trim().toLowerCase(Locale.ROOT)) {
            case "photo", "image" -> List.of(String.valueOf(MediaType.IMAGE.getValue()));
            case "video" -> List.of(String.valueOf(MediaType.VIDEO.getValue()));
            default -> throw new IllegalArgumentException("不支持的媒体类型：" + type);
        };
    }

    private MediaFileView toView(MediaFilesListItemInfoData item) {
        MediaFilesListItemExtData ext = item.getExt();
        String suffix = item.getSuffix() == null ? "" : item.getSuffix();
        String createdAt = item.getCreatedAt();
        if ((createdAt == null || createdAt.isBlank()) && ext != null) {
            createdAt = ext.getCreateTime();
        }
        String fileName = item.getFileName();
        if (fileName == null || fileName.isBlank()) {
            fileName = "media-" + item.getFileId();
            if (!suffix.isBlank()) {
                fileName += "." + suffix;
            }
        }
        return new MediaFileView(
                item.getFileId(),
                fileName,
                suffix,
                item.getSize(),
                mediaType(item, suffix),
                item.getType(),
                createdAt,
                item.getDeviceSn(),
                item.getObjectKey(),
                item.getFilePath(),
                ext == null ? 0 : ext.getWidth(),
                ext == null ? 0 : ext.getHeight(),
                ext == null ? null : ext.getImageType(),
                item.getFlightId());
    }

    private String mediaType(MediaFilesListItemInfoData item, String suffix) {
        try {
            MediaType type = MediaType.fromValue(item.getType());
            if (type == MediaType.IMAGE) {
                return "image";
            }
            if (type == MediaType.VIDEO) {
                return "video";
            }
        } catch (RuntimeException ignored) {
            // 未知枚举值时回退到后缀判断
        }
        String normalized = suffix == null ? "" : suffix.toLowerCase(Locale.ROOT).replace(".", "");
        if (IMAGE_SUFFIXES.contains(normalized)) {
            return "image";
        }
        if (VIDEO_SUFFIXES.contains(normalized)) {
            return "video";
        }
        return "other";
    }

    private MediaServiceModule requireMedia() {
        Workspace workspace = deviceSdkService.workspace();
        if (workspace == null) {
            throw new MediaException("SDK 尚未就绪，无法访问媒体库");
        }
        MediaServiceModule module = workspace.getMediaServiceModule();
        if (module == null) {
            throw new MediaException("SDK 未提供媒体服务模块");
        }
        return module;
    }

    private static void await(CountDownLatch latch, long timeoutMs, String message) {
        try {
            if (!latch.await(timeoutMs, TimeUnit.MILLISECONDS)) {
                throw new MediaException(message);
            }
        } catch (InterruptedException error) {
            Thread.currentThread().interrupt();
            throw new MediaException("操作被中断", error);
        }
    }

    private static String describe(FlightHubError error) {
        if (error == null) {
            return "未知错误";
        }
        StringBuilder text = new StringBuilder();
        text.append(error.getErrorCode()).append(" (http=").append(error.getHttpCode())
                .append(", server=").append(error.getServerCode())
                .append(", device=").append(error.getDeviceCode()).append(')');
        if (error.getServerMessage() != null && !error.getServerMessage().isBlank()) {
            text.append(' ').append(error.getServerMessage());
        }
        return text.toString();
    }

    private static String describe(Throwable error) {
        return error.getMessage() == null ? error.getClass().getSimpleName() : error.getMessage();
    }

    /** 媒体 SDK 调用失败。 */
    public static class MediaException extends RuntimeException {
        public MediaException(String message) {
            super(message);
        }

        public MediaException(String message, Throwable cause) {
            super(message, cause);
        }
    }
}
