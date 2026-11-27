package com.skyfalcon.platform.model;

/**
 * 机场详情中的子设备（飞机、负载、遥控器）。
 */
public record SubDeviceView(
        String sn,
        String nickname,
        String modelKey,
        String modelName,
        String deviceClass,
        boolean online,
        String firmwareVersion,
        int firmwareStatus,
        int workingStatus
) {
}
