package com.skyfalcon.platform.agent;

import com.fasterxml.jackson.databind.JsonNode;
import java.util.List;

/** AI Agent 的请求 / 视图模型。 */
public final class AgentModels {

    public record PlanRequest(String message) {
    }

    public record ExecuteRequest(String planId, List<String> approvedStepIds,
                                 List<String> highRiskApprovals) {
    }

    public record CancelRequest(String planId) {
    }

    public record StepView(String id, String title, String tool, JsonNode arguments, String risk,
                           List<String> dependsOn, String reason, boolean readOnly) {
    }

    public record StepResult(String stepId, String title, String tool, String status, String output,
                             long startedAt, long finishedAt) {
    }

    public record PlanView(String planId, String message, String summary, String answer,
                           List<StepView> steps, List<String> highRiskStepIds, String status,
                           long createdAt, long expiresAt, String error,
                           List<StepResult> results) {
    }

    public record ExecuteResponse(String planId, String status, String message) {
    }

    private AgentModels() {
    }
}
