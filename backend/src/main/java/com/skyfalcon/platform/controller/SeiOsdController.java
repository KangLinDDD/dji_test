package com.skyfalcon.platform.controller;

import com.skyfalcon.platform.service.SeiOsdService;
import java.util.Map;
import java.util.NoSuchElementException;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.ExceptionHandler;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

/**
 * SEI 与 OSD 控制接口。SEI 数据本身通过 WebSocket（/ws/telemetry）推送，这里只负责
 * 会话的开启、停止、状态查询与 OSD 快照。
 */
@RestController
@RequestMapping("/api/sei")
public class SeiOsdController {

    private final SeiOsdService seiOsdService;

    public SeiOsdController(SeiOsdService seiOsdService) {
        this.seiOsdService = seiOsdService;
    }

    @GetMapping("/status")
    public SeiOsdService.SeiStatusView status() {
        return seiOsdService.status();
    }

    @PostMapping("/start")
    public SeiOsdService.SeiStatusView start(@RequestBody StartRequest request) {
        return seiOsdService.start(request == null ? null : request.droneSn());
    }

    @PostMapping("/stop")
    public SeiOsdService.SeiStatusView stop() {
        return seiOsdService.stop();
    }

    @GetMapping("/osd")
    public Map<String, Object> osd(@RequestParam String droneSn) {
        return seiOsdService.osdSnapshot(droneSn);
    }

    public record StartRequest(String droneSn) {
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

    @ExceptionHandler(SeiOsdService.SeiException.class)
    public ResponseEntity<Map<String, String>> upstream(SeiOsdService.SeiException error) {
        return ResponseEntity.status(502).body(Map.of("error", error.getMessage()));
    }
}
