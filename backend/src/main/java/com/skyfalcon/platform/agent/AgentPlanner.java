package com.skyfalcon.platform.agent;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ArrayNode;
import com.fasterxml.jackson.databind.node.ObjectNode;
import com.skyfalcon.platform.model.DeviceSnapshot;
import com.skyfalcon.platform.service.DeviceSdkService;
import java.io.IOException;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Component;

/**
 * 调用大模型把自然语言需求转换为结构化执行计划，并在落库前完成：
 * 工具白名单、参数 Schema、依赖关系与步骤数量校验。
 */
@Component
public class AgentPlanner {

    private static final Logger log = LoggerFactory.getLogger(AgentPlanner.class);

    private static final String SYSTEM_PROMPT = """
            你是「云隼 SkyFalcon」无人机运营平台的 AI Agent 规划器。你的职责是把用户需求转换成可执行的 MCP 工具调用计划。
            你只能使用用户消息中给出的 MCP 工具，禁止编造工具名，禁止使用 sim_ 开头的仿真工具。

            只输出一个严格 JSON 对象，不要输出 Markdown 代码块或任何解释文字。JSON 结构：
            {
              "summary": "一句话概括本次计划",
              "answer": "可选：不需要调用工具时的直接回答",
              "steps": [
                {
                  "id": "s1",
                  "title": "人类可读的步骤标题",
                  "tool": "fh_xxx",
                  "arguments": { ... },
                  "dependsOn": [],
                  "risk": "low|medium|high",
                  "reason": "为什么需要这一步 / 影响说明"
                }
              ]
            }

            规则：
            1. 每一步的 arguments 必须符合该工具 inputSchema 的 required、type 与 enum，不得缺少必填参数。
            2. 设备 SN、任务 UUID 等必须来自「设备上下文」，不确定时先规划只读查询步骤，禁止猜测 SN。
            3. 写操作（起飞、返航、航线执行、媒体删除、设备控制、固件升级等）需在 reason 中说明影响；高风险动作 risk 填 high。
            4. 步骤之间存在数据或顺序依赖时用 dependsOn 引用前置步骤 id；无依赖用空数组。
            5. 不要包含 fh_connect，系统会在执行前自动建立会话。
            6. 若无需调用工具即可回答，steps 返回空数组，并在 answer 中给出中文回答。
            7. 若需求不明确、缺少关键参数或超出工具能力，steps 返回空数组，在 answer 中说明原因并给出可选建议。
            8. 计划最多 8 步，只保留完成需求所必需的最少步骤；只读查询优先，不在未要求时执行写操作。
            """;

    private final DeviceSdkService deviceService;
    private final AgentToolCatalog toolCatalog;
    private final AgentProperties properties;
    private final ObjectMapper mapper;
    private final HttpClient http = HttpClient.newBuilder()
            .connectTimeout(Duration.ofSeconds(15))
            .build();

    public AgentPlanner(DeviceSdkService deviceService, AgentToolCatalog toolCatalog,
                        AgentProperties properties, ObjectMapper mapper) {
        this.deviceService = deviceService;
        this.toolCatalog = toolCatalog;
        this.properties = properties;
        this.mapper = mapper;
    }

    public PlanDraft plan(String message) {
        String deviceContext = loadDeviceContext();
        String catalog = toolCatalog.compactCatalogJson();
        String prompt = "【用户需求】\n" + message
                + "\n\n【设备上下文（平台设备注册表，可直接使用其中 SN）】\n" + deviceContext
                + "\n\n【可用 MCP 工具】\n" + catalog
                + "\n\n请根据以上信息输出执行计划 JSON。";

        String output = callLlm(prompt);
        try {
            return parseAndValidate(output);
        } catch (PlanValidationException firstError) {
            log.warn("Agent 计划未通过校验，尝试修复一次：{}", firstError.getMessage());
            String repairPrompt = prompt
                    + "\n\n【上一次输出（未通过校验，仅作修复参考）】\n" + abbreviate(output, 24_000)
                    + "\n\n【校验错误】\n" + String.join("\n", firstError.errors)
                    + "\n\n请修正上述问题后重新输出完整 JSON，不要输出任何解释。";
            String repaired = callLlm(repairPrompt);
            try {
                return parseAndValidate(repaired);
            } catch (PlanValidationException secondError) {
                throw new AgentException("计划未通过 Schema / 白名单校验：" + secondError.getMessage());
            }
        }
    }

    /**
     * 设备上下文只读取平台自己的 SDK 设备注册表，不调用任何 MCP 工具。
     * 这样「生成计划」阶段对 MCP 只有 tools/list 发现，不存在 tools/call；
     * 工具调用严格发生在用户确认之后。
     */
    private String loadDeviceContext() {
        List<DeviceSnapshot> devices = deviceService.snapshots();
        if (devices.isEmpty()) {
            return "（平台当前尚未同步到设备。请规划只读查询步骤获取设备列表，不要猜测 SN。）";
        }
        ObjectNode root = mapper.createObjectNode();
        ArrayNode items = root.putArray("devices");
        for (DeviceSnapshot device : devices) {
            ObjectNode item = items.addObject();
            item.put("sn", device.sn());
            item.put("name", device.name());
            item.put("model", device.modelName());
            item.put("class", device.deviceClass());
            if (device.parentSn() != null && !device.parentSn().isBlank()) {
                item.put("parent_sn", device.parentSn());
            }
            item.put("online", device.online());
        }
        return abbreviate(root.toString(), 6000);
    }

    private String callLlm(String prompt) {
        AgentProperties.Llm config = properties.getLlm();
        ObjectNode body = mapper.createObjectNode();
        body.put("model", config.getModel());
        body.put("max_tokens", config.getMaxTokens());
        body.put("system", SYSTEM_PROMPT);
        ArrayNode messages = body.putArray("messages");
        ObjectNode user = messages.addObject();
        user.put("role", "user");
        user.put("content", prompt);

        HttpRequest.Builder builder = HttpRequest.newBuilder(
                        URI.create(trimTrailingSlash(config.getBaseUrl()) + "/v1/messages"))
                .timeout(Duration.ofMillis(config.getTimeoutMs()))
                .header("Content-Type", "application/json")
                .header("anthropic-version", "2023-06-01")
                .POST(HttpRequest.BodyPublishers.ofString(body.toString(), StandardCharsets.UTF_8));
        String key = config.getApiKey().isBlank() ? config.getAuthToken() : config.getApiKey();
        if (!key.isBlank()) {
            builder.header("x-api-key", key);
        }
        try {
            HttpResponse<String> response = http.send(builder.build(), HttpResponse.BodyHandlers.ofString());
            if (response.statusCode() / 100 != 2) {
                throw new AgentException("规划模型调用失败：HTTP " + response.statusCode()
                        + " " + abbreviate(response.body(), 400));
            }
            JsonNode node = mapper.readTree(response.body());
            StringBuilder text = new StringBuilder();
            for (JsonNode item : node.path("content")) {
                if ("text".equals(item.path("type").asText())) {
                    text.append(item.path("text").asText(""));
                }
            }
            if (text.isEmpty()) {
                throw new AgentException("规划模型未返回文本内容");
            }
            return text.toString();
        } catch (IOException error) {
            throw new AgentException("规划模型调用失败：" + error.getMessage(), error);
        } catch (InterruptedException error) {
            Thread.currentThread().interrupt();
            throw new AgentException("规划模型调用被中断", error);
        }
    }

    private PlanDraft parseAndValidate(String output) {
        JsonNode plan = extractJson(output);
        if (plan == null || !plan.isObject()) {
            throw new PlanValidationException(List.of("模型输出不是合法 JSON 对象"));
        }
        String summary = plan.path("summary").asText("").trim();
        String answer = plan.path("answer").asText("").trim();
        JsonNode stepArray = plan.path("steps");
        if (!stepArray.isArray()) {
            throw new PlanValidationException(List.of("steps 必须是数组"));
        }
        int maxSteps = properties.getMaxSteps();
        if (stepArray.size() > maxSteps) {
            throw new PlanValidationException(List.of("步骤数量 " + stepArray.size() + " 超过上限 " + maxSteps));
        }

        List<String> errors = new ArrayList<>();
        List<AgentModels.StepView> steps = new ArrayList<>();
        Set<String> ids = new LinkedHashSet<>();
        int index = 0;
        for (JsonNode stepNode : stepArray) {
            index++;
            String id = stepNode.path("id").asText("").trim();
            if (id.isBlank()) {
                id = "s" + index;
            }
            if (!ids.add(id)) {
                errors.add("步骤 id 重复：" + id);
                continue;
            }
            String tool = stepNode.path("tool").asText("").trim();
            String title = stepNode.path("title").asText("").trim();
            if (title.isBlank()) {
                title = tool;
            }
            JsonNode arguments = stepNode.path("arguments");
            if (arguments.isMissingNode() || arguments.isNull()) {
                arguments = mapper.createObjectNode();
            }
            if (!arguments.isObject()) {
                errors.add("步骤 " + id + " 的 arguments 必须是对象");
                continue;
            }
            List<String> dependsOn = new ArrayList<>();
            JsonNode dependsArray = stepNode.path("dependsOn");
            if (dependsArray.isArray()) {
                Set<String> seen = new HashSet<>();
                for (JsonNode dependency : dependsArray) {
                    String value = dependency.asText("").trim();
                    if (!value.isBlank() && seen.add(value)) {
                        dependsOn.add(value);
                    }
                }
            }
            List<String> toolErrors = toolCatalog.validate(tool, arguments);
            if (!toolErrors.isEmpty()) {
                String stepId = id;
                errors.addAll(toolErrors.stream()
                        .map(error -> "步骤 " + stepId + "：" + error)
                        .toList());
                continue;
            }
            String risk = toolCatalog.riskWithModelHint(tool, arguments,
                    stepNode.path("risk").asText(""));
            String reason = stepNode.path("reason").asText("").trim();
            steps.add(new AgentModels.StepView(id, title, tool, arguments, risk, dependsOn, reason,
                    "low".equals(risk)));
        }

        for (AgentModels.StepView step : steps) {
            for (String dependency : step.dependsOn()) {
                if (dependency.equals(step.id())) {
                    errors.add("步骤 " + step.id() + " 不能依赖自身");
                } else if (!ids.contains(dependency)) {
                    errors.add("步骤 " + step.id() + " 依赖了不存在的步骤 " + dependency);
                }
            }
        }
        if (errors.isEmpty() && hasCycle(steps)) {
            errors.add("步骤依赖存在环，无法确定执行顺序");
        }
        if (steps.isEmpty() && answer.isBlank()) {
            errors.add("未规划任何工具步骤，且没有给出直接回答");
        }
        if (!errors.isEmpty()) {
            throw new PlanValidationException(errors);
        }
        if (summary.isBlank()) {
            summary = steps.isEmpty() ? "直接回答" : "执行计划包含 " + steps.size() + " 个步骤";
        }
        return new PlanDraft(summary, answer, List.copyOf(steps));
    }

    private JsonNode extractJson(String output) {
        if (output == null) {
            return null;
        }
        String text = output.trim();
        int start = text.indexOf('{');
        int end = text.lastIndexOf('}');
        if (start < 0 || end <= start) {
            return null;
        }
        try {
            return mapper.readTree(text.substring(start, end + 1));
        } catch (IOException error) {
            return null;
        }
    }

    private boolean hasCycle(List<AgentModels.StepView> steps) {
        Map<String, Integer> indegree = new HashMap<>();
        Map<String, List<String>> edges = new HashMap<>();
        for (AgentModels.StepView step : steps) {
            indegree.put(step.id(), 0);
            edges.put(step.id(), new ArrayList<>());
        }
        for (AgentModels.StepView step : steps) {
            for (String dependency : step.dependsOn()) {
                if (!indegree.containsKey(dependency)) {
                    continue;
                }
                edges.get(dependency).add(step.id());
                indegree.merge(step.id(), 1, Integer::sum);
            }
        }
        List<String> ready = new ArrayList<>();
        indegree.forEach((id, degree) -> {
            if (degree == 0) {
                ready.add(id);
            }
        });
        int visited = 0;
        while (!ready.isEmpty()) {
            String id = ready.remove(0);
            visited++;
            for (String next : edges.getOrDefault(id, List.of())) {
                int degree = indegree.merge(next, -1, Integer::sum);
                if (degree == 0) {
                    ready.add(next);
                }
            }
        }
        return visited != steps.size();
    }

    private static String trimTrailingSlash(String value) {
        if (value == null || value.isBlank()) {
            return "";
        }
        return value.endsWith("/") ? value.substring(0, value.length() - 1) : value;
    }

    private static String abbreviate(String value, int max) {
        if (value == null) {
            return "";
        }
        return value.length() <= max ? value : value.substring(0, max) + "…";
    }

    public record PlanDraft(String summary, String answer, List<AgentModels.StepView> steps) {
    }

    private static final class PlanValidationException extends RuntimeException {
        private final List<String> errors;

        private PlanValidationException(List<String> errors) {
            super(String.join("；", errors));
            this.errors = errors;
        }
    }
}
