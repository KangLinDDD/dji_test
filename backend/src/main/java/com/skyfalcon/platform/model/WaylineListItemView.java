package com.skyfalcon.platform.model;

import java.util.List;

/**
 * 航线库条目。
 *
 * @param uuid       航线唯一标识
 * @param name       航线名称
 * @param types      航线类型码
 * @param droneType  适配机型
 * @param size       KMZ 文件大小（字节）
 * @param payloadTypes 载荷类型
 * @param updatedAt  最后更新时间（epoch 毫秒）
 * @param aiWayline  是否为 AI 航线
 */
public record WaylineListItemView(
        String uuid,
        String name,
        List<Integer> types,
        String droneType,
        int size,
        List<String> payloadTypes,
        long updatedAt,
        boolean aiWayline) {
}
