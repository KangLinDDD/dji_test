package com.skyfalcon.platform.agent;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ArrayNode;
import com.fasterxml.jackson.databind.node.ObjectNode;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import org.springframework.stereotype.Component;

/**
 * MCP 工具白名单、参数 Schema 校验与风险分级。
 *
 * <p>白名单只允许 fh_*（FlightHub 业务工具），仿真注入类 sim_* 一律拒绝。
 * 风险等级取「系统分级」与「模型自评」的较高值，高风险步骤在执行前必须单独确认。
 */
@Component
public class AgentToolCatalog {

    /** 触碰飞行器 / 机场物理动作或不可逆操作的工具。 */
    private static final Set<String> HIGH_RISK_TOOLS = Set.of(
            "fh_takeoff", "fh_emergency_stop", "fh_flyto", "fh_stick_move", "fh_return_home",
            "fh_poi", "fh_drc_connect", "fh_drc_disconnect", "fh_control_acquire",
            "fh_control_release", "fh_payload_acquire", "fh_payload_release",
            "fh_wayline_execute", "fh_wayline_control", "fh_device_debug", "fh_media_delete",
            "fh_firmware", "fh_device_manage", "fh_flight_task", "fh_workspace",
            "fh_flight_area_manage", "fh_flight_area_sync", "fh_unlock_license",
            "fh_offline_map", "fh_dock_control", "fh_camera", "fh_live_start", "fh_live_sync",
            "fh_media_record", "fh_media_upload", "fh_searchlight", "fh_speaker",
            "fh_psdk_widget", "fh_psdk_resource", "fh_setting", "fh_tcas", "fh_inflight_wayline",
            "fh_testflight", "fh_ai_identify", "fh_ai_model", "fh_terra", "fh_ops");

    /** 不含 action 参数的只读工具。 */
    private static final Set<String> READ_ONLY_TOOLS = Set.of(
            "fh_connect", "fh_device_list", "fh_device_recommend", "fh_drone_snapshot",
            "fh_dock_snapshot", "fh_osd_snapshot", "fh_session_info", "fh_wayline_status",
            "fh_wayline_recommend", "fh_media_list", "fh_media_download", "fh_flight_area_list");

    /** 无 action 前缀也可判定为只读的动作。 */
    private static final Set<String> READ_ONLY_ACTIONS = Set.of(
            "status", "detail", "events", "ranges", "catalog", "read", "track", "summary",
            "devices", "progress", "quality", "compatibility", "release_note", "hms_current",
            "available_range", "audience_count", "dock_live_capacity", "dock_live_status",
            "listen_import", "listen_workspace_changed", "listen_light_state", "listen_progress",
            "listen_status", "listen_stop", "listen_visual_scout_status",
            "listen_visual_scout_obstacle", "listen_visual_scout_abnormal",
            "listen_ephemeris_download_state", "listen_state_summary", "listen_state_speaker",
            "listen_state_searchlight", "listen_device_list", "list_active_blockers");

    private final McpClient mcpClient;
    private final ObjectMapper mapper;

    private volatile JsonNode cachedCatalog;
    private volatile Map<String, JsonNode> cachedSchemas;

    public AgentToolCatalog(McpClient mcpClient, ObjectMapper mapper) {
        this.mcpClient = mcpClient;
        this.mapper = mapper;
    }

    public boolean whitelisted(String name) {
        return name != null && name.startsWith("fh_") && !name.startsWith("sim_");
    }

    public JsonNode schema(String name) {
        return schemas().get(name);
    }

    /** 面向 LLM 的精简工具清单：名称、描述、required 与参数类型/枚举。 */
    public String compactCatalogJson() {
        JsonNode cached = cachedCatalog;
        if (cached == null) {
            cached = buildCatalog();
            cachedCatalog = cached;
        }
        return cached.toString();
    }

    /** 参数 Schema 校验，返回错误描述；空列表表示通过。 */
    public List<String> validate(String name, JsonNode arguments) {
        List<String> errors = new ArrayList<>();
        if (!whitelisted(name)) {
            errors.add("工具 " + name + " 不在白名单内");
            return errors;
        }
        JsonNode schema = schema(name);
        if (schema == null || !schema.isObject()) {
            errors.add("工具 " + name + " 没有可用的参数 Schema");
            return errors;
        }
        JsonNode args = arguments;
        if (args == null || args.isNull()) {
            args = mapper.createObjectNode();
        }
        if (!args.isObject()) {
            errors.add("工具 " + name + " 的 arguments 必须是对象");
            return errors;
        }
        validateObject(name, args, schema, errors);
        return errors;
    }

    /** 计算风险等级（low / medium / high），并吸收 LLM 自评的更高等级。 */
    public String risk(String name, JsonNode arguments) {
        String action = arguments == null ? "" : arguments.path("action").asText("").trim();
        String computed;
        if (isReadOnly(action) || (action.isBlank() && READ_ONLY_TOOLS.contains(name))) {
            computed = "low";
        } else if (HIGH_RISK_TOOLS.contains(name)) {
            computed = "high";
        } else {
            computed = "medium";
        }
        return computed;
    }

    public String riskWithModelHint(String name, JsonNode arguments, String modelRisk) {
        String computed = risk(name, arguments);
        String normalized = normalizeRisk(modelRisk);
        if (normalized == null) {
            return computed;
        }
        return rank(normalized) > rank(computed) ? normalized : computed;
    }

    public static String normalizeRisk(String value) {
        if (value == null) {
            return null;
        }
        String normalized = value.trim().toLowerCase(Locale.ROOT);
        return switch (normalized) {
            case "low", "medium", "high" -> normalized;
            default -> null;
        };
    }

    public static int rank(String risk) {
        return switch (risk) {
            case "high" -> 3;
            case "medium" -> 2;
            default -> 1;
        };
    }

    private boolean isReadOnly(String action) {
        if (action == null || action.isBlank()) {
            return false;
        }
        String value = action.toLowerCase(Locale.ROOT);
        if (value.startsWith("list") || value.startsWith("get") || value.startsWith("query")
                || value.startsWith("check") || value.startsWith("available_")
                || value.startsWith("audience_") || value.startsWith("search_")
                || value.startsWith("model_") || value.startsWith("quality_")) {
            return true;
        }
        return READ_ONLY_ACTIONS.contains(value);
    }

    private Map<String, JsonNode> schemas() {
        Map<String, JsonNode> cached = cachedSchemas;
        if (cached != null) {
            return cached;
        }
        Map<String, JsonNode> result = new HashMap<>();
        for (JsonNode tool : mcpClient.tools()) {
            String name = tool.path("name").asText("");
            if (whitelisted(name)) {
                result.put(name, tool.path("inputSchema"));
            }
        }
        cachedSchemas = result;
        return result;
    }

    private JsonNode buildCatalog() {
        ArrayNode catalog = mapper.createArrayNode();
        for (Map.Entry<String, JsonNode> entry : schemas().entrySet()) {
            JsonNode tool = findTool(entry.getKey());
            ObjectNode item = catalog.addObject();
            item.put("name", entry.getKey());
            item.put("description", abbreviate(tool.path("description").asText(""), 220));

            JsonNode schema = entry.getValue();
            ObjectNode compact = item.putObject("inputSchema");
            JsonNode required = schema.path("required");
            if (required.isArray() && !required.isEmpty()) {
                compact.set("required", required);
            }
            ObjectNode properties = compact.putObject("properties");
            JsonNode source = schema.path("properties");
            if (source.isObject()) {
                source.fields().forEachRemaining(field -> {
                    JsonNode property = field.getValue();
                    ObjectNode compactProperty = properties.putObject(field.getKey());
                    JsonNode type = property.path("type");
                    if (!type.isMissingNode()) {
                        compactProperty.set("type", type);
                    }
                    JsonNode enumValues = property.path("enum");
                    if (enumValues.isArray()) {
                        compactProperty.set("enum", enumValues);
                    }
                    JsonNode items = property.path("items");
                    if (items.isObject() && !items.path("type").isMissingNode()) {
                        compactProperty.putObject("items").set("type", items.path("type"));
                    }
                    String description = property.path("description").asText("");
                    if (!description.isBlank()) {
                        compactProperty.put("description", abbreviate(description, 90));
                    }
                });
            }
        }
        return catalog;
    }

    private JsonNode findTool(String name) {
        for (JsonNode tool : mcpClient.tools()) {
            if (name.equals(tool.path("name").asText())) {
                return tool;
            }
        }
        return mapper.createObjectNode();
    }

    private void validateObject(String path, JsonNode value, JsonNode schema, List<String> errors) {
        JsonNode required = schema.path("required");
        if (required.isArray()) {
            for (JsonNode item : required) {
                String field = item.asText("");
                if (!field.isBlank() && !value.has(field)) {
                    errors.add("缺少必填参数 " + path + "." + field);
                }
            }
        }
        JsonNode properties = schema.path("properties");
        if (!properties.isObject()) {
            return;
        }
        var fields = value.fields();
        while (fields.hasNext()) {
            Map.Entry<String, JsonNode> field = fields.next();
            JsonNode propertySchema = properties.get(field.getKey());
            if (propertySchema == null) {
                continue;
            }
            validateValue(path + "." + field.getKey(), field.getValue(), propertySchema, errors);
        }
    }

    private void validateValue(String path, JsonNode value, JsonNode schema, List<String> errors) {
        if (value == null || schema == null || !schema.isObject()) {
            return;
        }
        if (value.isNull()) {
            return;
        }
        JsonNode enumValues = schema.path("enum");
        if (enumValues.isArray()) {
            boolean matched = false;
            for (JsonNode allowed : enumValues) {
                if (allowed.equals(value)) {
                    matched = true;
                    break;
                }
                if (allowed.isTextual() && value.isTextual()
                        && allowed.asText().equalsIgnoreCase(value.asText())) {
                    matched = true;
                    break;
                }
            }
            if (!matched) {
                errors.add(path + " 的值 " + value + " 不在枚举 " + enumValues + " 中");
                return;
            }
        }
        JsonNode typeNode = schema.path("type");
        List<String> types = new ArrayList<>();
        if (typeNode.isTextual()) {
            types.add(typeNode.asText());
        } else if (typeNode.isArray()) {
            typeNode.forEach(item -> types.add(item.asText()));
        }
        if (!types.isEmpty() && types.stream().noneMatch(type -> matchesType(type, value))) {
            errors.add(path + " 类型应为 " + types + "，实际为 " + value.getNodeType());
            return;
        }
        if (value.isArray() && schema.path("items").isObject()) {
            int index = 0;
            for (JsonNode item : value) {
                validateValue(path + "[" + index + "]", item, schema.path("items"), errors);
                index++;
            }
        }
        if (value.isObject() && schema.path("properties").isObject()) {
            validateObject(path, value, schema, errors);
        }
    }

    private boolean matchesType(String type, JsonNode value) {
        return switch (type) {
            case "string" -> value.isTextual();
            case "integer" -> value.isIntegralNumber();
            case "number" -> value.isNumber();
            case "boolean" -> value.isBoolean();
            case "array" -> value.isArray();
            case "object" -> value.isObject();
            case "null" -> value.isNull();
            default -> true;
        };
    }

    private static String abbreviate(String value, int max) {
        if (value == null) {
            return "";
        }
        String singleLine = value.replaceAll("\\s+", " ").trim();
        return singleLine.length() <= max ? singleLine : singleLine.substring(0, max) + "…";
    }

}
