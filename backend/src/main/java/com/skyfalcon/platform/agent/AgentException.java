package com.skyfalcon.platform.agent;

/** Agent 规划或执行失败（上游 LLM / MCP 不可用、计划未通过校验等）。 */
public class AgentException extends RuntimeException {

    public AgentException(String message) {
        super(message);
    }

    public AgentException(String message, Throwable cause) {
        super(message, cause);
    }
}
