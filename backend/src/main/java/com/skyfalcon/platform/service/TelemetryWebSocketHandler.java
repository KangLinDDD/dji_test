package com.skyfalcon.platform.service;

import com.fasterxml.jackson.databind.ObjectMapper;
import java.io.IOException;
import java.util.Map;
import java.util.concurrent.CopyOnWriteArraySet;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Component;
import org.springframework.web.socket.CloseStatus;
import org.springframework.web.socket.TextMessage;
import org.springframework.web.socket.WebSocketSession;
import org.springframework.web.socket.handler.TextWebSocketHandler;

/**
 * 遥测推送通道：SEI（帧级）与 OSD（秒级）通过 WebSocket 广播给前端。
 *
 * <p>每个浏览器会话独立维护发送锁，避免 SDK 回调线程并发写同一 WebSocket 造成状态错乱。
 */
@Component
public class TelemetryWebSocketHandler extends TextWebSocketHandler {

    private static final Logger log = LoggerFactory.getLogger(TelemetryWebSocketHandler.class);

    private final CopyOnWriteArraySet<WebSocketSession> sessions = new CopyOnWriteArraySet<>();
    private final ObjectMapper objectMapper;

    public TelemetryWebSocketHandler(ObjectMapper objectMapper) {
        this.objectMapper = objectMapper;
    }

    @Override
    public void afterConnectionEstablished(WebSocketSession session) {
        sessions.add(session);
        log.info("遥测 WebSocket 已连接：{}（当前 {} 个客户端）", session.getId(), sessions.size());
        send(session, Map.of("type", "hello", "ts", System.currentTimeMillis()));
    }

    @Override
    protected void handleTextMessage(WebSocketSession session, TextMessage message) {
        String payload = message.getPayload();
        if (payload != null && payload.contains("\"ping\"")) {
            send(session, Map.of("type", "pong", "ts", System.currentTimeMillis()));
        }
    }

    @Override
    public void afterConnectionClosed(WebSocketSession session, CloseStatus status) {
        sessions.remove(session);
        log.info("遥测 WebSocket 已断开：{}（剩余 {} 个客户端）", session.getId(), sessions.size());
    }

    @Override
    public void handleTransportError(WebSocketSession session, Throwable exception) {
        sessions.remove(session);
        log.debug("遥测 WebSocket 传输异常：{}", exception.getMessage());
    }

    public int clientCount() {
        return sessions.size();
    }

    public void broadcast(Object payload) {
        if (sessions.isEmpty()) {
            return;
        }
        try {
            broadcastText(objectMapper.writeValueAsString(payload));
        } catch (IOException error) {
            log.warn("遥测消息序列化失败", error);
        }
    }

    public void broadcastText(String json) {
        for (WebSocketSession session : sessions) {
            sendText(session, json);
        }
    }

    private void send(WebSocketSession session, Object payload) {
        try {
            sendText(session, objectMapper.writeValueAsString(payload));
        } catch (IOException error) {
            log.warn("遥测消息序列化失败", error);
        }
    }

    private void sendText(WebSocketSession session, String json) {
        if (session == null || !session.isOpen()) {
            sessions.remove(session);
            return;
        }
        synchronized (session) {
            try {
                session.sendMessage(new TextMessage(json));
            } catch (IOException error) {
                sessions.remove(session);
                try {
                    session.close(CloseStatus.SERVER_ERROR);
                } catch (IOException ignored) {
                    // 关闭失败时忽略，会话已从集合移除
                }
            }
        }
    }
}
