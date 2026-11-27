package com.skyfalcon.platform.model;

import java.util.List;

/**
 * 数据看板总览。
 *
 * @param status           SDK 状态：CONNECTING / READY / ERROR / DISABLED
 * @param lastSyncAt       最近一次成功拉取设备列表的时间（epoch millis），0 表示尚未成功
 * @param refreshIntervalMs 后端轮询间隔，前端据此决定刷新频率
 */
public record DashboardOverview(
        String status,
        String sdkVersion,
        String error,
        long lastSyncAt,
        long generatedAt,
        long refreshIntervalMs,
        DeviceCounts airports,
        DeviceCounts aircraft,
        List<DeviceSnapshot> devices
) {
}
