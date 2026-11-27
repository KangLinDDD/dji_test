package com.skyfalcon.platform.model;

/**
 * 看板展示用的设备快照。位置来自 SDK 实时推送，未知时为 null，绝不补造。
 *
 * @param deviceClass SDK 原始设备类型：airport / dock / drone
 * @param locatedAt   最近一次收到位置的时间（epoch millis）
 */
public record DeviceSnapshot(
        String sn,
        String name,
        String modelName,
        String modelKey,
        String deviceClass,
        String parentSn,
        String parentName,
        boolean online,
        Double latitude,
        Double longitude,
        Double height,
        Long locatedAt
) {
}
