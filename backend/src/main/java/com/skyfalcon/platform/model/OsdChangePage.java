package com.skyfalcon.platform.model;

import java.util.List;

/**
 * 增量拉取 OSD 变更记录的结果。客户端用 latestSeq 作为下一次的 since。
 */
public record OsdChangePage(
        String sn,
        long latestSeq,
        List<OsdChangeView> items
) {
}
