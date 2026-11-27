package com.skyfalcon.platform.controller;

import com.skyfalcon.platform.model.TaskCreateResultView;
import com.skyfalcon.platform.model.TaskPage;
import com.skyfalcon.platform.model.TaskView;
import com.skyfalcon.platform.service.TaskService;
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
 * 任务管理接口：列表 / 详情 / 创建 / 删除 / 暂停 / 恢复。
 *
 * <p>暂停与恢复通过飞机级控制模块下发；创建任务的 {@code sn} 必须是机场 SN。
 */
@RestController
@RequestMapping("/api/tasks")
public class TaskController {

    private final TaskService taskService;

    public TaskController(TaskService taskService) {
        this.taskService = taskService;
    }

    @GetMapping
    public TaskPage list(@RequestParam(defaultValue = "1") int page,
                         @RequestParam(defaultValue = "20") int pageSize,
                         @RequestParam(required = false) Integer status,
                         @RequestParam(required = false) String name) {
        return taskService.list(page, pageSize, status, name);
    }

    @GetMapping("/{uuid}")
    public TaskView detail(@PathVariable String uuid) {
        return taskService.detail(uuid);
    }

    @PostMapping
    public TaskCreateResultView create(@RequestBody TaskService.CreateTaskCommand command) {
        return taskService.create(command);
    }

    @PostMapping("/{uuid}/pause")
    public Map<String, Object> pause(@PathVariable String uuid) {
        taskService.pause(uuid);
        return Map.of("uuid", uuid, "status", 3);
    }

    @PostMapping("/{uuid}/resume")
    public Map<String, Object> resume(@PathVariable String uuid) {
        taskService.resume(uuid);
        return Map.of("uuid", uuid, "status", 2);
    }

    @DeleteMapping("/{uuid}")
    public Map<String, Object> delete(@PathVariable String uuid) {
        taskService.delete(uuid);
        return Map.of("uuid", uuid, "deleted", true);
    }

    @ExceptionHandler(NoSuchElementException.class)
    public ResponseEntity<Map<String, String>> notFound(NoSuchElementException error) {
        return ResponseEntity.status(404).body(Map.of("error", error.getMessage()));
    }

    @ExceptionHandler(IllegalArgumentException.class)
    public ResponseEntity<Map<String, String>> badRequest(IllegalArgumentException error) {
        return ResponseEntity.badRequest().body(Map.of("error", error.getMessage()));
    }

    @ExceptionHandler(TaskService.TaskException.class)
    public ResponseEntity<Map<String, String>> upstream(TaskService.TaskException error) {
        return ResponseEntity.status(502).body(Map.of("error", error.getMessage()));
    }
}
