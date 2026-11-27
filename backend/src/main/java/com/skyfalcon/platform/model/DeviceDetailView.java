package com.skyfalcon.platform.model;

import java.util.List;

/**
 * 设备详情。字段来自 SDK {@code getDeviceDetailInfo}，与内存实时快照合并。
 */
public record DeviceDetailView(
        String sn,
        String name,
        String deviceName,
        String nickname,
        String modelKey,
        String modelName,
        String deviceClass,
        String parentSn,
        boolean online,
        Double latitude,
        Double longitude,
        Double height,
        Long locatedAt,
        String firmwareVersion,
        Integer firmwareStatus,
        Integer workingStatus,
        String completeMachineSn,
        Long deviceAddTime,
        List<SubDeviceView> subDevices,
        boolean detailLoaded,
        String detailError
) {
}
