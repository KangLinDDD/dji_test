package com.skyfalcon.platform.controller;

import com.skyfalcon.platform.agent.AgentException;
import com.skyfalcon.platform.agent.AgentModels;
import com.skyfalcon.platform.agent.AgentService;
import java.util.Map;
import java.util.NoSuchElementException;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.ExceptionHandler;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

/**
 * AI Agent 接口：自然语言需求 → 结构化计划 → 人工确认 → 按依赖执行。
 *
 * <p>执行进度通过 /ws/telemetry 的 type=agent 消息推送。
 */
@RestController
@RequestMapping("/api/agent")
public class AgentController {

    private final AgentService agentService;

    public AgentController(AgentService agentService) {
        this.agentService = agentService;
    }

    @PostMapping("/plan")
    public AgentModels.PlanView plan(@RequestBody AgentModels.PlanRequest request) {
        return agentService.plan(request == null ? null : request.message());
    }

    @PostMapping("/execute")
    public AgentModels.ExecuteResponse execute(@RequestBody AgentModels.ExecuteRequest request) {
        return agentService.execute(request);
    }

    @PostMapping("/cancel")
    public AgentModels.ExecuteResponse cancel(@RequestBody AgentModels.CancelRequest request) {
        if (request == null || request.planId() == null) {
            throw new IllegalArgumentException("planId 不能为空");
        }
        return agentService.cancel(request.planId());
    }

    @GetMapping("/plan/{planId}")
    public AgentModels.PlanView plan(@PathVariable String planId) {
        return agentService.getPlan(planId);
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

    @ExceptionHandler(AgentException.class)
    public ResponseEntity<Map<String, String>> upstream(AgentException error) {
        return ResponseEntity.status(502).body(Map.of("error", error.getMessage()));
    }
}
