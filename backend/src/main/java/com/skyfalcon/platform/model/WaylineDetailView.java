package com.skyfalcon.platform.model;

import java.util.Map;

/**
 * 航线详情：包含 KMZ 元数据与编辑期/执行期告警。
 *
 * @param uuid            航线唯一标识
 * @param name            航线名称
 * @param md5             KMZ 文件摘要
 * @param suffix          文件后缀
 * @param updatedAt       最后更新时间（epoch 毫秒）
 * @param deletedAt       删除时间（epoch 毫秒，0 表示未删除）
 * @param editorWarnings  编辑器告警
 * @param executeWarnings 执行前告警
 */
public record WaylineDetailView(
        String uuid,
        String name,
        String md5,
        String suffix,
        long updatedAt,
        long deletedAt,
        Map<String, String> editorWarnings,
        Map<String, String> executeWarnings) {
}
