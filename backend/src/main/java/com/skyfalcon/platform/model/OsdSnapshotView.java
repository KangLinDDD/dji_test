package com.skyfalcon.platform.model;

import java.util.List;

/**
 * 设备当前的 OSD 字段快照。
 */
public record OsdSnapshotView(
        String sn,
        boolean online,
        Long updatedAt,
        long changeCount,
        List<OsdFieldView> fields
) {
}
