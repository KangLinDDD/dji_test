package com.skyfalcon.platform.agent;

import com.skyfalcon.platform.service.TelemetryWebSocketHandler;
import jakarta.annotation.PreDestroy;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.NoSuchElementException;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.atomic.AtomicBoolean;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Service;

/**
 * AI Agent 计划生命周期：生成 → 人工确认（含高风险步骤单独确认）→ 按依赖顺序执行 → 进度广播。
 *
 * <p>未经确认的计划不会调用任何 MCP 写工具；执行过程失败即停，并在 WebSocket 上回传每一步结果。
 */
@Service
public class AgentService {

    private static final Logger log = LoggerFactory.getLogger(AgentService.class);

    public static final String STATUS_ANSWERED = "answered";
    public static final String STATUS_AWAITING = "awaiting_confirmation";
    public static final String STATUS_EXECUTING = "executing";
    public static final String STATUS_COMPLETED = "completed";
    public static final String STATUS_FAILED = "failed";
    public static final String STATUS_EXPIRED = "expired";
    public static final String STATUS_CANCELLED = "cancelled";

    private final AgentPlanner planner;
    private final McpClient mcpClient;
    private final TelemetryWebSocketHandler broadcaster;
    private final AgentProperties properties;

    private final Map<String, PlanState> plans = new ConcurrentHashMap<>();
    private final AtomicBoolean executing = new AtomicBoolean(false);
    private final ExecutorService executor = Executors.newSingleThreadExecutor(runnable -> {
        Thread thread = new Thread(runnable, "agent-executor");
        thread.setDaemon(true);
        return thread;
    });

    public AgentService(AgentPlanner planner, McpClient mcpClient,
                        TelemetryWebSocketHandler broadcaster, AgentProperties properties) {
        this.planner = planner;
        this.mcpClient = mcpClient;
        this.broadcaster = broadcaster;
        this.properties = properties;
    }

    public AgentModels.PlanView plan(String message) {
        if (message == null || message.isBlank()) {
            throw new IllegalArgumentException("需求内容不能为空");
        }
        String request = message.trim();
        log.info("Agent 收到需求：{}", abbreviate(request, 200));
        AgentPlanner.PlanDraft draft = planner.plan(request);

        long now = System.currentTimeMillis();
        String planId = "plan_" + UUID.randomUUID().toString().replace("-", "").substring(0, 12);
        List<String> highRiskStepIds = draft.steps().stream()
                .filter(step -> "high".equals(step.risk()))
                .map(AgentModels.StepView::id)
                .toList();
        PlanState state = new PlanState(planId, request, draft.summary(), draft.answer(),
                draft.steps(), highRiskStepIds, now, now + properties.getPlanTtlMs());
        if (draft.steps().isEmpty()) {
            state.status = STATUS_ANSWERED;
        }
        plans.put(planId, state);
        cleanup();
        log.info("Agent 生成计划 {}：{} 步，高风险 {} 步", planId, draft.steps().size(),
                highRiskStepIds.size());
        return view(state);
    }

    public AgentModels.ExecuteResponse execute(AgentModels.ExecuteRequest request) {
        if (request == null || request.planId() == null || request.planId().isBlank()) {
            throw new IllegalArgumentException("planId 不能为空");
        }
        PlanState state = plans.get(request.planId());
        if (state == null) {
            throw new NoSuchElementException("计划不存在或已过期：" + request.planId());
        }
        synchronized (state) {
            if (isExpired(state)) {
                state.status = STATUS_EXPIRED;
                throw new IllegalStateException("计划已过期，请重新生成");
            }
            if (STATUS_ANSWERED.equals(state.status)) {
                throw new IllegalStateException("该计划是直接回答，无需执行");
            }
            if (!STATUS_AWAITING.equals(state.status)) {
                throw new IllegalStateException("计划当前状态为 " + state.status + "，不能重复执行");
            }
            Set<String> approved = request.approvedStepIds() == null
                    ? Set.of()
                    : new HashSet<>(request.approvedStepIds());
            List<String> missing = state.steps.stream()
                    .map(AgentModels.StepView::id)
                    .filter(id -> !approved.contains(id))
                    .toList();
            if (!missing.isEmpty()) {
                throw new IllegalStateException("计划尚未完整确认，未确认步骤：" + String.join(", ", missing));
            }
            Set<String> highRiskApproved = request.highRiskApprovals() == null
                    ? Set.of()
                    : new HashSet<>(request.highRiskApprovals());
            List<String> unconfirmed = state.steps.stream()
                    .filter(step -> "high".equals(step.risk()))
                    .filter(step -> !highRiskApproved.contains(step.id()))
                    .map(step -> step.id() + "（" + step.title() + "）")
                    .toList();
            if (!unconfirmed.isEmpty()) {
                throw new IllegalStateException("高风险步骤需要单独确认：" + String.join("、", unconfirmed));
            }
            if (!executing.compareAndSet(false, true)) {
                throw new IllegalStateException("已有 Agent 计划正在执行，请稍后重试");
            }
            state.status = STATUS_EXECUTING;
            state.error = null;
            log.info("Agent 计划 {} 已确认，开始执行", state.planId);
            try {
                executor.submit(() -> run(state));
            } catch (RuntimeException error) {
                executing.set(false);
                state.status = STATUS_AWAITING;
                throw new IllegalStateException("执行任务提交失败：" + error.getMessage());
            }
            return new AgentModels.ExecuteResponse(state.planId, state.status, "计划已确认，开始执行");
        }
    }

    /** 放弃尚未执行的计划；已开始的执行不可撤销（失败即停，无批量回滚）。 */
    public AgentModels.ExecuteResponse cancel(String planId) {
        PlanState state = plans.get(planId);
        if (state == null) {
            throw new NoSuchElementException("计划不存在或已过期：" + planId);
        }
        synchronized (state) {
            if (STATUS_EXECUTING.equals(state.status)) {
                throw new IllegalStateException("计划正在执行，无法放弃");
            }
            if (!STATUS_AWAITING.equals(state.status)) {
                throw new IllegalStateException("计划当前状态为 " + state.status + "，无法放弃");
            }
            state.status = STATUS_CANCELLED;
            log.info("Agent 计划 {} 已放弃", planId);
            return new AgentModels.ExecuteResponse(planId, state.status, "计划已放弃");
        }
    }

    public AgentModels.PlanView getPlan(String planId) {
        PlanState state = plans.get(planId);
        if (state == null) {
            throw new NoSuchElementException("计划不存在或已过期：" + planId);
        }
        if (isExpired(state)) {
            state.status = STATUS_EXPIRED;
        }
        return view(state);
    }

    private void run(PlanState state) {
        List<AgentModels.StepView> order = executionOrder(state.steps);
        broadcast("started", state, Map.of(
                "summary", state.summary,
                "steps", order.size()));
        boolean failed = false;
        String failure = null;
        try {
            mcpClient.ensureSession();
            for (AgentModels.StepView step : order) {
                broadcastStep(state, step, "running", "", 0);
                long startedAt = System.currentTimeMillis();
                try {
                    McpClient.ToolResult result = mcpClient.callTool(step.tool(), step.arguments());
                    long finishedAt = System.currentTimeMillis();
                    if (result.isError()) {
                        String message = result.text().isBlank()
                                ? "工具返回错误" : abbreviate(result.text(), 6000);
                        state.results.put(step.id(), new AgentModels.StepResult(step.id(), step.title(),
                                step.tool(), "failed", message, startedAt, finishedAt));
                        broadcastStep(state, step, "failed", message, finishedAt - startedAt);
                        failure = "步骤 " + step.id() + "（" + step.title() + "）执行失败：" + message;
                        failed = true;
                        break;
                    }
                    String output = abbreviate(result.text(), 6000);
                    state.results.put(step.id(), new AgentModels.StepResult(step.id(), step.title(),
                            step.tool(), "success", output, startedAt, finishedAt));
                    broadcastStep(state, step, "success", output, finishedAt - startedAt);
                } catch (RuntimeException error) {
                    long finishedAt = System.currentTimeMillis();
                    String message = error.getMessage() == null ? "调用异常" : error.getMessage();
                    state.results.put(step.id(), new AgentModels.StepResult(step.id(), step.title(),
                            step.tool(), "failed", message, startedAt, finishedAt));
                    broadcastStep(state, step, "failed", message, finishedAt - startedAt);
                    failure = "步骤 " + step.id() + "（" + step.title() + "）执行失败：" + message;
                    failed = true;
                    break;
                }
            }
            if (failed) {
                markSkipped(state, order);
            }
            state.status = failed ? STATUS_FAILED : STATUS_COMPLETED;
            state.error = failure;
            log.info("Agent 计划 {} 执行结束：{}", state.planId, state.status);
            broadcast("finished", state, Map.of(
                    "status", state.status,
                    "error", failure == null ? "" : abbreviate(failure, 1000)));
        } catch (RuntimeException error) {
            state.status = STATUS_FAILED;
            state.error = error.getMessage() == null ? "执行失败" : error.getMessage();
            markSkipped(state, order);
            log.warn("Agent 计划 {} 执行失败：{}", state.planId, state.error);
            broadcast("finished", state, Map.of(
                    "status", state.status,
                    "error", abbreviate(state.error, 1000)));
        } finally {
            executing.set(false);
        }
    }

    private void markSkipped(PlanState state, List<AgentModels.StepView> order) {
        for (AgentModels.StepView step : order) {
            if (state.results.containsKey(step.id())) {
                continue;
            }
            state.results.put(step.id(), new AgentModels.StepResult(step.id(), step.title(),
                    step.tool(), "skipped", "", 0, 0));
            broadcastStep(state, step, "skipped", "", 0);
        }
    }

    private void broadcastStep(PlanState state, AgentModels.StepView step, String status,
                               String output, long durationMs) {
        Map<String, Object> data = new LinkedHashMap<>();
        data.put("stepId", step.id());
        data.put("title", step.title());
        data.put("tool", step.tool());
        data.put("risk", step.risk());
        data.put("status", status);
        data.put("output", abbreviate(output, 2200));
        data.put("durationMs", durationMs);
        broadcast("step", state, data);
    }

    private void broadcast(String event, PlanState state, Map<String, Object> data) {
        Map<String, Object> payload = new LinkedHashMap<>();
        payload.put("type", "agent");
        payload.put("event", event);
        payload.put("planId", state.planId);
        payload.put("status", state.status);
        payload.put("summary", state.summary);
        payload.put("ts", System.currentTimeMillis());
        payload.putAll(data);
        broadcaster.broadcast(payload);
    }

    private AgentModels.PlanView view(PlanState state) {
        List<AgentModels.StepResult> results = state.results.values().stream()
                .sorted(Comparator.comparingInt(result -> stepIndex(state, result.stepId())))
                .toList();
        return new AgentModels.PlanView(state.planId, state.message, state.summary, state.answer,
                state.steps, state.highRiskStepIds, state.status, state.createdAt, state.expiresAt,
                state.error, results);
    }

    private int stepIndex(PlanState state, String stepId) {
        for (int i = 0; i < state.steps.size(); i++) {
            if (state.steps.get(i).id().equals(stepId)) {
                return i;
            }
        }
        return Integer.MAX_VALUE;
    }

    private List<AgentModels.StepView> executionOrder(List<AgentModels.StepView> steps) {
        Map<String, AgentModels.StepView> byId = new LinkedHashMap<>();
        Map<String, Integer> indegree = new HashMap<>();
        Map<String, List<String>> edges = new HashMap<>();
        for (AgentModels.StepView step : steps) {
            byId.put(step.id(), step);
            indegree.put(step.id(), 0);
            edges.put(step.id(), new ArrayList<>());
        }
        for (AgentModels.StepView step : steps) {
            for (String dependency : step.dependsOn()) {
                if (!byId.containsKey(dependency)) {
                    continue;
                }
                edges.get(dependency).add(step.id());
                indegree.merge(step.id(), 1, Integer::sum);
            }
        }
        List<AgentModels.StepView> order = new ArrayList<>();
        Set<String> done = new HashSet<>();
        while (order.size() < steps.size()) {
            AgentModels.StepView next = null;
            for (AgentModels.StepView step : steps) {
                if (done.contains(step.id()) || indegree.getOrDefault(step.id(), 0) != 0) {
                    continue;
                }
                next = step;
                break;
            }
            if (next == null) {
                // 校验阶段已排除环；这里兜底按原顺序执行剩余步骤
                for (AgentModels.StepView step : steps) {
                    if (!done.contains(step.id())) {
                        order.add(step);
                    }
                }
                break;
            }
            done.add(next.id());
            order.add(next);
            for (String dependent : edges.getOrDefault(next.id(), List.of())) {
                indegree.merge(dependent, -1, Integer::sum);
            }
        }
        return order;
    }

    private boolean isExpired(PlanState state) {
        return System.currentTimeMillis() > state.expiresAt
                && (STATUS_AWAITING.equals(state.status) || STATUS_EXPIRED.equals(state.status));
    }

    private void cleanup() {
        long cutoff = System.currentTimeMillis() - properties.getPlanTtlMs() * 2;
        plans.entrySet().removeIf(entry -> entry.getValue().expiresAt < cutoff);
    }

    private static String abbreviate(String value, int max) {
        if (value == null) {
            return "";
        }
        return value.length() <= max ? value : value.substring(0, max) + "…";
    }

    @PreDestroy
    public void shutdown() {
        executor.shutdownNow();
    }

    private static final class PlanState {
        private final String planId;
        private final String message;
        private final String summary;
        private final String answer;
        private final List<AgentModels.StepView> steps;
        private final List<String> highRiskStepIds;
        private final long createdAt;
        private final long expiresAt;
        private final Map<String, AgentModels.StepResult> results = new ConcurrentHashMap<>();
        private volatile String status = STATUS_AWAITING;
        private volatile String error;

        private PlanState(String planId, String message, String summary, String answer,
                          List<AgentModels.StepView> steps, List<String> highRiskStepIds,
                          long createdAt, long expiresAt) {
            this.planId = planId;
            this.message = message;
            this.summary = summary;
            this.answer = answer;
            this.steps = steps;
            this.highRiskStepIds = highRiskStepIds;
            this.createdAt = createdAt;
            this.expiresAt = expiresAt;
        }
    }
}
