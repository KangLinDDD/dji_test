package com.skyfalcon.platform.controller;

import com.skyfalcon.platform.model.WaylineDetailView;
import com.skyfalcon.platform.model.WaylinePage;
import com.skyfalcon.platform.service.WaylineService;
import java.util.List;
import java.util.Map;
import java.util.NoSuchElementException;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.DeleteMapping;
import org.springframework.web.bind.annotation.ExceptionHandler;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

/**
 * 航线库接口。航线图形化创建/编辑由前端 WaylineEditor 组件直接对接 SDK，这里仅暴露
 * 列表、详情、重命名与批量删除。
 */
@RestController
@RequestMapping("/api/waylines")
public class WaylineController {

    private final WaylineService waylineService;

    public WaylineController(WaylineService waylineService) {
        this.waylineService = waylineService;
    }

    @GetMapping
    public WaylinePage list(@RequestParam(defaultValue = "1") int page,
                            @RequestParam(defaultValue = "20") int pageSize) {
        return waylineService.list(page, pageSize);
    }

    @GetMapping("/{uuid}")
    public WaylineDetailView detail(@PathVariable String uuid) {
        return waylineService.detail(uuid);
    }

    @PutMapping("/{uuid}")
    public Map<String, Object> rename(@PathVariable String uuid, @RequestBody RenameRequest request) {
        waylineService.rename(uuid, request == null ? null : request.name());
        return Map.of("uuid", uuid, "name", request == null ? null : request.name());
    }

    @DeleteMapping
    public Map<String, Object> delete(@RequestBody DeleteRequest request) {
        int deleted = waylineService.delete(request == null ? null : request.uuids());
        return Map.of("deleted", deleted);
    }

    public record RenameRequest(String name) {
    }

    public record DeleteRequest(List<String> uuids) {
    }

    @ExceptionHandler(NoSuchElementException.class)
    public ResponseEntity<Map<String, String>> notFound(NoSuchElementException error) {
        return ResponseEntity.status(404).body(Map.of("error", error.getMessage()));
    }

    @ExceptionHandler(IllegalArgumentException.class)
    public ResponseEntity<Map<String, String>> badRequest(IllegalArgumentException error) {
        return ResponseEntity.badRequest().body(Map.of("error", error.getMessage()));
    }

    @ExceptionHandler(WaylineService.WaylineException.class)
    public ResponseEntity<Map<String, String>> upstream(WaylineService.WaylineException error) {
        return ResponseEntity.status(502).body(Map.of("error", error.getMessage()));
    }
}
