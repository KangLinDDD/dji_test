package com.skyfalcon.platform.model;

/** 一类设备的在线 / 离线统计。 */
public record DeviceCounts(int online, int offline, int total) {

    public static DeviceCounts of(int online, int offline) {
        return new DeviceCounts(online, offline, online + offline);
    }
}
