package com.skyfalcon.platform.model;

import java.util.List;

/**
 * 媒体列表游标分页结果。
 *
 * <p>SDK 使用 startIndex / nextIndex 作为游标：请求时 cursor 为当前起点，下一次请求使用
 * nextIndex；当 nextIndex 不大于 cursor 或列表为空时 hasMore=false。
 */
public record MediaPage(List<MediaFileView> items, int cursor, int nextIndex, int pageSize,
                        int total, boolean hasMore) {
}
