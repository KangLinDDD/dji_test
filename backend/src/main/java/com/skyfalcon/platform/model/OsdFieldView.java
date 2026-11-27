package com.skyfalcon.platform.model;

/**
 * 单个 OSD 遥测字段。value 为已完成格式化的展示值，避免前端猜测单位。
 *
 * @param source 数据来源：dock-osd / drone-osd / device-state
 */
public record OsdFieldView(
        String key,
        String label,
        String value,
        String unit,
        Long updatedAt,
        String source
) {
}
