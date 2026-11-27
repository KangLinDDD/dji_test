package com.skyfalcon.platform.agent;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ArrayNode;
import com.fasterxml.jackson.databind.node.ObjectNode;
import jakarta.annotation.PreDestroy;
import java.io.BufferedReader;
import java.io.IOException;
import java.io.InputStream;
import java.io.InputStreamReader;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.Map;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;
import java.util.concurrent.atomic.AtomicLong;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Component;

/**
 * dji-cloud-api MCP 客户端（SSE 传输 + JSON-RPC 2.0）。
 *
 * <p>连接流程：GET {base}{path}/sse → 等待 endpoint 事件 → initialize →
 * notifications/initialized → tools/list。之后所有 tools/call 通过 POST 到 endpoint。
 * 工具调用前会自动执行一次 fh_connect（SDK 会话是所有设备工具的前置条件）。
 */
@Component
public class McpClient {

    private static final Logger log = LoggerFactory.getLogger(McpClient.class);
    private static final String PROTOCOL_VERSION = "2025-06-18";

    private final AgentProperties properties;
    private final ObjectMapper mapper;

    private final HttpClient http = HttpClient.newBuilder()
            .connectTimeout(Duration.ofSeconds(10))
            .build();
    private final Map<Long, CompletableFuture<JsonNode>> pending = new ConcurrentHashMap<>();
    private final AtomicLong requestIds = new AtomicLong();
    private final AtomicLong generation = new AtomicLong();
    private final Object connectLock = new Object();

    private volatile String endpointPath;
    private volatile boolean ready;
    private volatile JsonNode tools;
    private volatile CountDownLatch endpointLatch;
    private volatile Thread sseThread;
    private volatile InputStream sseStream;
    private volatile long lastSessionAt;

    public McpClient(AgentProperties properties, ObjectMapper mapper) {
        this.properties = properties;
        this.mapper = mapper;
        this.tools = mapper.createArrayNode();
    }

    /** 返回工具清单（首次调用会建立 MCP 连接）。 */
    public JsonNode tools() {
        ensureConnected();
        return tools;
    }

    /**
     * 确保 MCP 会话可用。fh_connect 是设备类工具的前置条件，按 TTL 复用。
     */
    public void ensureSession() {
        long now = System.currentTimeMillis();
        if (now - lastSessionAt < properties.getMcp().getSessionTtlMs()) {
            return;
        }
        synchronized (this) {
            now = System.currentTimeMillis();
            if (now - lastSessionAt < properties.getMcp().getSessionTtlMs()) {
                return;
            }
            ToolResult result = callTool("fh_connect", mapper.createObjectNode());
            if (result.isError()) {
                throw new AgentException("MCP 会话建立失败：" + abbreviate(result.text(), 400));
            }
            lastSessionAt = now;
            log.info("MCP SDK 会话已建立（fh_connect）");
        }
    }

    /** 调用 MCP 工具。 */
    public ToolResult callTool(String name, JsonNode arguments) {
        log.info("MCP tools/call：{}", name);
        ensureConnected();
        ObjectNode params = mapper.createObjectNode();
        params.put("name", name);
        params.set("arguments", arguments == null || arguments.isNull()
                ? mapper.createObjectNode()
                : arguments);
        JsonNode response = rpc("tools/call", params, properties.getMcp().getCallTimeoutMs());
        JsonNode result = response.path("result");
        if (result.isMissingNode() || result.isNull()) {
            throw new AgentException("MCP 工具 " + name + " 未返回结果");
        }
        boolean isError = result.path("isError").asBoolean(false);
        return new ToolResult(isError, extractText(result.path("content")), result);
    }

    public void ensureConnected() {
        if (ready && endpointPath != null && sseThread != null && sseThread.isAlive()) {
            return;
        }
        synchronized (connectLock) {
            if (ready && endpointPath != null && sseThread != null && sseThread.isAlive()) {
                return;
            }
            closeQuietly();
            connect();
        }
    }

    private void connect() {
        AgentProperties.Mcp config = properties.getMcp();
        String url = trimTrailingSlash(config.getBaseUrl()) + trimTrailingSlash(config.getPath()) + "/sse";
        endpointLatch = new CountDownLatch(1);
        log.info("连接 MCP SSE：{}", url);
        HttpRequest.Builder builder = HttpRequest.newBuilder(URI.create(url))
                .timeout(Duration.ofMillis(config.getConnectTimeoutMs()))
                .header("Accept", "text/event-stream")
                .GET();
        if (!config.getToken().isBlank()) {
            builder.header("Authorization", "Bearer " + config.getToken());
        }
        try {
            HttpResponse<InputStream> response = http.send(builder.build(),
                    HttpResponse.BodyHandlers.ofInputStream());
            if (response.statusCode() / 100 != 2) {
                response.body().close();
                throw new AgentException("MCP SSE 连接失败：HTTP " + response.statusCode());
            }
            sseStream = response.body();
            long currentGeneration = generation.incrementAndGet();
            InputStream stream = sseStream;
            sseThread = new Thread(() -> readEvents(stream, currentGeneration), "agent-mcp-sse");
            sseThread.setDaemon(true);
            sseThread.start();
            if (!endpointLatch.await(config.getConnectTimeoutMs(), TimeUnit.MILLISECONDS)) {
                throw new AgentException("MCP SSE 等待 endpoint 超时");
            }
            if (endpointPath == null) {
                throw new AgentException("MCP SSE 未返回 endpoint");
            }

            ObjectNode init = mapper.createObjectNode();
            init.put("protocolVersion", PROTOCOL_VERSION);
            init.set("capabilities", mapper.createObjectNode());
            ObjectNode clientInfo = init.putObject("clientInfo");
            clientInfo.put("name", "skyfalcon-agent");
            clientInfo.put("version", "1.0.0");
            rpc("initialize", init, config.getConnectTimeoutMs());
            notify("notifications/initialized");

            JsonNode listed = rpc("tools/list", mapper.createObjectNode(), config.getConnectTimeoutMs());
            JsonNode toolArray = listed.path("result").path("tools");
            if (toolArray.isArray()) {
                tools = toolArray;
            }
            ready = true;
            log.info("MCP 已就绪：{} 个工具，endpoint={}", tools.size(), endpointPath);
        } catch (InterruptedException error) {
            Thread.currentThread().interrupt();
            throw new AgentException("MCP 连接被中断", error);
        } catch (IOException error) {
            closeQuietly();
            throw new AgentException("MCP 连接失败：" + error.getMessage(), error);
        } catch (RuntimeException error) {
            closeQuietly();
            throw error;
        }
    }

    private JsonNode rpc(String method, JsonNode params, long timeoutMs) {
        String endpoint = endpointPath;
        if (endpoint == null) {
            throw new AgentException("MCP 尚未建立 endpoint");
        }
        long id = requestIds.incrementAndGet();
        ObjectNode payload = mapper.createObjectNode();
        payload.put("jsonrpc", "2.0");
        payload.put("id", id);
        payload.put("method", method);
        if (params != null && !params.isNull()) {
            payload.set("params", params);
        }
        CompletableFuture<JsonNode> future = new CompletableFuture<>();
        pending.put(id, future);
        try {
            postJson(endpoint, payload);
        } catch (RuntimeException error) {
            pending.remove(id);
            throw error;
        }
        try {
            JsonNode response = future.get(timeoutMs, TimeUnit.MILLISECONDS);
            JsonNode error = response.path("error");
            if (!error.isMissingNode() && !error.isNull()) {
                String message = error.path("message").asText("MCP 调用失败");
                throw new AgentException(message);
            }
            return response;
        } catch (TimeoutException error) {
            pending.remove(id);
            throw new AgentException("MCP " + method + " 超时（" + timeoutMs + " ms）", error);
        } catch (InterruptedException error) {
            pending.remove(id);
            Thread.currentThread().interrupt();
            throw new AgentException("MCP " + method + " 被中断", error);
        } catch (java.util.concurrent.ExecutionException error) {
            pending.remove(id);
            throw new AgentException("MCP " + method + " 失败：" + error.getCause().getMessage(), error);
        }
    }

    private void notify(String method) {
        ObjectNode payload = mapper.createObjectNode();
        payload.put("jsonrpc", "2.0");
        payload.put("method", method);
        try {
            postJson(endpointPath, payload);
        } catch (RuntimeException error) {
            log.debug("MCP 通知 {} 发送失败：{}", method, error.getMessage());
        }
    }

    private void postJson(String endpoint, ObjectNode payload) {
        AgentProperties.Mcp config = properties.getMcp();
        HttpRequest.Builder builder = HttpRequest.newBuilder(URI.create(trimTrailingSlash(config.getBaseUrl()) + endpoint))
                .timeout(Duration.ofMillis(config.getConnectTimeoutMs()))
                .header("Content-Type", "application/json")
                .header("Accept", "application/json, text/event-stream")
                .POST(HttpRequest.BodyPublishers.ofString(payload.toString(), StandardCharsets.UTF_8));
        if (!config.getToken().isBlank()) {
            builder.header("Authorization", "Bearer " + config.getToken());
        }
        try {
            HttpResponse<String> response = http.send(builder.build(), HttpResponse.BodyHandlers.ofString());
            if (response.statusCode() / 100 != 2) {
                throw new AgentException("MCP 请求失败：HTTP " + response.statusCode()
                        + " " + abbreviate(response.body(), 300));
            }
        } catch (IOException error) {
            throw new AgentException("MCP 请求发送失败：" + error.getMessage(), error);
        } catch (InterruptedException error) {
            Thread.currentThread().interrupt();
            throw new AgentException("MCP 请求被中断", error);
        }
    }

    private void readEvents(InputStream stream, long currentGeneration) {
        String event = null;
        StringBuilder data = new StringBuilder();
        try (BufferedReader reader = new BufferedReader(
                new InputStreamReader(stream, StandardCharsets.UTF_8))) {
            String line;
            while ((line = reader.readLine()) != null) {
                if (line.isEmpty()) {
                    if (data.length() > 0) {
                        handleEvent(event, data.toString());
                    }
                    event = null;
                    data.setLength(0);
                    continue;
                }
                if (line.startsWith(":")) {
                    continue;
                }
                if (line.startsWith("event:")) {
                    event = line.substring(6).trim();
                } else if (line.startsWith("data:")) {
                    if (data.length() > 0) {
                        data.append('\n');
                    }
                    data.append(line.substring(5).stripLeading());
                }
            }
        } catch (IOException error) {
            if (ready) {
                log.warn("MCP SSE 读取结束：{}", error.getMessage());
            }
        } finally {
            if (generation.get() == currentGeneration) {
                ready = false;
                endpointPath = null;
                AgentException closed = new AgentException("MCP SSE 连接已关闭");
                for (Map.Entry<Long, CompletableFuture<JsonNode>> entry : pending.entrySet()) {
                    entry.getValue().completeExceptionally(closed);
                }
                pending.clear();
            }
        }
    }

    private void handleEvent(String event, String data) {
        if ("endpoint".equals(event)) {
            endpointPath = data.trim();
            CountDownLatch latch = endpointLatch;
            if (latch != null) {
                latch.countDown();
            }
            return;
        }
        if (event != null && !"message".equals(event)) {
            return;
        }
        try {
            JsonNode node = mapper.readTree(data);
            JsonNode idNode = node.path("id");
            if (idNode.isNumber()) {
                CompletableFuture<JsonNode> future = pending.remove(idNode.asLong());
                if (future != null) {
                    future.complete(node);
                }
            }
        } catch (IOException error) {
            log.debug("忽略无法解析的 MCP SSE 消息：{}", abbreviate(data, 160));
        }
    }

    private String extractText(JsonNode content) {
        if (content == null || !content.isArray()) {
            return "";
        }
        StringBuilder text = new StringBuilder();
        for (JsonNode item : (ArrayNode) content) {
            if ("text".equals(item.path("type").asText())) {
                if (text.length() > 0) {
                    text.append('\n');
                }
                text.append(item.path("text").asText(""));
            }
        }
        return text.toString();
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

    private void closeQuietly() {
        generation.incrementAndGet();
        ready = false;
        endpointPath = null;
        InputStream stream = sseStream;
        sseStream = null;
        if (stream != null) {
            try {
                stream.close();
            } catch (IOException ignored) {
                // 关闭失败时忽略
            }
        }
        Thread thread = sseThread;
        sseThread = null;
        if (thread != null && thread != Thread.currentThread()) {
            thread.interrupt();
        }
    }

    @PreDestroy
    public void shutdown() {
        closeQuietly();
    }

    public record ToolResult(boolean isError, String text, JsonNode raw) {
    }
}
