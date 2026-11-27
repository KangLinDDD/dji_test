package com.skyfalcon.platform.model;

import java.util.Map;

/**
 * 机场 / 飞机状态快照，来自 SDK {@code getDockDeviceStatus} / {@code getDroneDeviceStatus}。
 * properties 为字段名到格式化值的映射，原样透传 SDK 提供的数值。
 */
public record DeviceStatusSnapshot(
        String sn,
        boolean online,
        long updatedTime,
        String modelKey,
        String modelName,
        Map<String, Object> properties
) {
}
