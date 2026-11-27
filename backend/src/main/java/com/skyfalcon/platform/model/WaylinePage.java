package com.skyfalcon.platform.model;

import java.util.List;

/**
 * 航线库分页结果。
 *
 * @param page     当前页（从 1 开始）
 * @param pageSize 每页条数
 * @param total    总条数
 * @param items    当前页数据
 */
public record WaylinePage(int page, int pageSize, int total, List<WaylineListItemView> items) {
}
