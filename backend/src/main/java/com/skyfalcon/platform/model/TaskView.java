package com.skyfalcon.platform.model;

import java.util.List;

/**
 * 航线任务视图。时间字段直接保留 SDK 返回的 ISO-8601 字符串，避免时区转换产生歧义。
 *
 * @param status 任务状态：0待开始 1启动失败 2执行中 3已暂停 4已终止 5成功
 *               6挂起 7超时 8部分执行 9准备中 10起飞排队中
 * @param sn     执行任务的机场 SN
 */
public record TaskView(
        String uuid,
        String name,
        int taskType,
        int status,
        String sn,
        String landingDockSn,
        String waylineUuid,
        String beginAt,
        String endAt,
        String runAt,
        String completedAt,
        String createdAt,
        String updatedAt,
        int currentWaypointIndex,
        int totalWaypoints,
        double waylineDuration,
        int mediaUploadStatus,
        boolean breakPointResume,
        String timeZone,
        int deviceType,
        double rthAltitude,
        int rthMode,
        int minBatteryCapacity,
        List<String> tags
) {
}
