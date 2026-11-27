package com.skyfalcon.platform.controller;

import com.skyfalcon.platform.model.MediaDownloadView;
import com.skyfalcon.platform.model.MediaPage;
import com.skyfalcon.platform.service.MediaService;
import java.util.List;
import java.util.Map;
import java.util.NoSuchElementException;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.DeleteMapping;
import org.springframework.web.bind.annotation.ExceptionHandler;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

/**
 * 媒体库接口：游标分页列表、下载地址与批量删除。
 *
 * <p>列表与下载地址均来自 FlightHub SDK 的 MediaServiceModule。
 */
@RestController
@RequestMapping("/api/media")
public class MediaController {

    private final MediaService mediaService;

    public MediaController(MediaService mediaService) {
        this.mediaService = mediaService;
    }

    @GetMapping
    public MediaPage list(@RequestParam(required = false) String deviceSn,
                          @RequestParam(required = false, defaultValue = "all") String type,
                          @RequestParam(defaultValue = "0") int cursor,
                          @RequestParam(defaultValue = "24") int pageSize) {
        return mediaService.list(deviceSn, type, cursor, pageSize);
    }

    @GetMapping("/{fileId}/download-url")
    public MediaDownloadView downloadUrl(@PathVariable long fileId) {
        return mediaService.downloadUrl(fileId);
    }

    @PostMapping("/download-urls")
    public List<MediaDownloadView> downloadUrls(@RequestBody DownloadUrlsRequest request) {
        return mediaService.downloadUrls(request == null ? null : request.objectKeys());
    }

    @DeleteMapping
    public Map<String, Object> delete(@RequestBody DeleteRequest request) {
        if (request == null) {
            throw new IllegalArgumentException("请求体不能为空");
        }
        if (!Boolean.TRUE.equals(request.confirm())) {
            throw new IllegalArgumentException("批量删除需要显式确认（confirm=true）");
        }
        int deleted = mediaService.delete(request.fileIds());
        return Map.of("deleted", deleted);
    }

    public record DownloadUrlsRequest(List<String> objectKeys) {
    }

    public record DeleteRequest(List<Long> fileIds, Boolean confirm) {
    }

    @ExceptionHandler(NoSuchElementException.class)
    public ResponseEntity<Map<String, String>> notFound(NoSuchElementException error) {
        return ResponseEntity.status(404).body(Map.of("error", error.getMessage()));
    }

    @ExceptionHandler(IllegalArgumentException.class)
    public ResponseEntity<Map<String, String>> badRequest(IllegalArgumentException error) {
        return ResponseEntity.badRequest().body(Map.of("error", error.getMessage()));
    }

    @ExceptionHandler(IllegalStateException.class)
    public ResponseEntity<Map<String, String>> conflict(IllegalStateException error) {
        return ResponseEntity.status(409).body(Map.of("error", error.getMessage()));
    }

    @ExceptionHandler(MediaService.MediaException.class)
    public ResponseEntity<Map<String, String>> upstream(MediaService.MediaException error) {
        return ResponseEntity.status(502).body(Map.of("error", error.getMessage()));
    }
}
