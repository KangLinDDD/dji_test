package com.skyfalcon.platform.model;

/**
 * OSD 字段变更记录。只有值真正变化时才会产生一条记录。
 */
public record OsdChangeView(
        long seq,
        String sn,
        String key,
        String label,
        String value,
        String previous,
        String unit,
        long at,
        String source
) {
}
