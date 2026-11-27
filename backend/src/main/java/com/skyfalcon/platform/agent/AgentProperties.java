package com.skyfalcon.platform.agent;

import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.stereotype.Component;

/** AI Agent 配置：MCP 工具服务与规划用大模型。 */
@Component
@ConfigurationProperties(prefix = "skyfalcon.agent")
public class AgentProperties {

    private final Mcp mcp = new Mcp();
    private final Llm llm = new Llm();
    private long planTtlMs = 600_000L;
    private int maxSteps = 8;

    public Mcp getMcp() {
        return mcp;
    }

    public Llm getLlm() {
        return llm;
    }

    public long getPlanTtlMs() {
        return planTtlMs;
    }

    public void setPlanTtlMs(long planTtlMs) {
        this.planTtlMs = planTtlMs;
    }

    public int getMaxSteps() {
        return maxSteps;
    }

    public void setMaxSteps(int maxSteps) {
        this.maxSteps = maxSteps;
    }

    public static class Mcp {
        private String baseUrl = "http://127.0.0.1:8080";
        private String path = "/pf-devkit/ai-plugin/mcp";
        private String token = "";
        private long connectTimeoutMs = 15_000L;
        private long callTimeoutMs = 120_000L;
        private long sessionTtlMs = 300_000L;

        public String getBaseUrl() {
            return baseUrl;
        }

        public void setBaseUrl(String baseUrl) {
            this.baseUrl = baseUrl;
        }

        public String getPath() {
            return path;
        }

        public void setPath(String path) {
            this.path = path;
        }

        public String getToken() {
            return token;
        }

        public void setToken(String token) {
            this.token = token;
        }

        public long getConnectTimeoutMs() {
            return connectTimeoutMs;
        }

        public void setConnectTimeoutMs(long connectTimeoutMs) {
            this.connectTimeoutMs = connectTimeoutMs;
        }

        public long getCallTimeoutMs() {
            return callTimeoutMs;
        }

        public void setCallTimeoutMs(long callTimeoutMs) {
            this.callTimeoutMs = callTimeoutMs;
        }

        public long getSessionTtlMs() {
            return sessionTtlMs;
        }

        public void setSessionTtlMs(long sessionTtlMs) {
            this.sessionTtlMs = sessionTtlMs;
        }
    }

    public static class Llm {
        private String baseUrl = "https://api.deepseek.com/anthropic";
        private String apiKey = "";
        private String authToken = "";
        private String model = "deepseek-flash";
        private int maxTokens = 4096;
        private long timeoutMs = 90_000L;

        public String getBaseUrl() {
            return baseUrl;
        }

        public void setBaseUrl(String baseUrl) {
            this.baseUrl = baseUrl;
        }

        public String getApiKey() {
            return apiKey;
        }

        public void setApiKey(String apiKey) {
            this.apiKey = apiKey;
        }

        public String getAuthToken() {
            return authToken;
        }

        public void setAuthToken(String authToken) {
            this.authToken = authToken;
        }

        public String getModel() {
            return model;
        }

        public void setModel(String model) {
            this.model = model;
        }

        public int getMaxTokens() {
            return maxTokens;
        }

        public void setMaxTokens(int maxTokens) {
            this.maxTokens = maxTokens;
        }

        public long getTimeoutMs() {
            return timeoutMs;
        }

        public void setTimeoutMs(long timeoutMs) {
            this.timeoutMs = timeoutMs;
        }
    }
}
