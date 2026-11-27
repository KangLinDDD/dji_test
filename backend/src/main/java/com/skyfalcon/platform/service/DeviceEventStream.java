package com.skyfalcon.platform.service;

import jakarta.annotation.PostConstruct;
import jakarta.annotation.PreDestroy;
import java.io.IOException;
import java.util.List;
import java.util.concurrent.ArrayBlockingQueue;
import java.util.concurrent.BlockingQueue;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.TimeUnit;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Service;
import org.springframework.web.servlet.mvc.method.annotation.SseEmitter;

/**
 * 设备 / OSD 事件的 SSE 广播器。
 *
 * <p>SDK 回调线程只负责入队，真正的网络发送在独立线程完成，避免一个慢客户端阻塞原生回调。
 * 队列满时丢弃最旧事件：遥测数据允许丢帧，但不能让服务端积压。
 */
@Service
public class DeviceEventStream {

    private static final Logger log = LoggerFactory.getLogger(DeviceEventStream.class);

    private static final int QUEUE_CAPACITY = 4096;
    private static final long HEARTBEAT_MS = 15_000L;

    private final List<SseEmitter> emitters = new CopyOnWriteArrayList<>();
    private final BlockingQueue<Event> queue = new ArrayBlockingQueue<>(QUEUE_CAPACITY);

    private volatile boolean running = true;
    private Thread worker;

    @PostConstruct
    void start() {
        worker = new Thread(this::drainLoop, "skyfalcon-event-push");
        worker.setDaemon(true);
        worker.start();
    }

    @PreDestroy
    void stop() {
        running = false;
        if (worker != null) {
            worker.interrupt();
        }
        for (SseEmitter emitter : emitters) {
            emitter.complete();
        }
        emitters.clear();
    }

    public SseEmitter subscribe() {
        SseEmitter emitter = new SseEmitter(0L);
        emitters.add(emitter);
        emitter.onCompletion(() -> emitters.remove(emitter));
        emitter.onTimeout(() -> {
            emitters.remove(emitter);
            emitter.complete();
        });
        emitter.onError(error -> emitters.remove(emitter));
        try {
            emitter.send(SseEmitter.event().name("ready").data(java.util.Map.of(
                    "at", System.currentTimeMillis(),
                    "clients", emitters.size())));
        } catch (IOException e) {
            emitters.remove(emitter);
        }
        return emitter;
    }

    public int clientCount() {
        return emitters.size();
    }

    public void publish(String event, Object data) {
        if (!running) {
            return;
        }
        Event item = new Event(event, data);
        if (!queue.offer(item)) {
            queue.poll();
            queue.offer(item);
        }
    }

    private void drainLoop() {
        long lastHeartbeat = System.currentTimeMillis();
        while (running) {
            Event event;
            try {
                event = queue.poll(500L, TimeUnit.MILLISECONDS);
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
                return;
            }
            if (event != null) {
                broadcast(event);
            }
            long now = System.currentTimeMillis();
            if (now - lastHeartbeat >= HEARTBEAT_MS) {
                lastHeartbeat = now;
                broadcast(new Event("ping", java.util.Map.of("at", now)));
            }
        }
    }

    private void broadcast(Event event) {
        if (emitters.isEmpty()) {
            return;
        }
        for (SseEmitter emitter : emitters) {
            try {
                emitter.send(SseEmitter.event().name(event.name()).data(event.data()));
            } catch (IOException | IllegalStateException e) {
                emitters.remove(emitter);
                try {
                    emitter.completeWithError(e);
                } catch (Throwable ignored) {
                    // 客户端已断开，忽略
                }
            }
        }
    }

    private record Event(String name, Object data) {
    }
}
