package com.skyfalcon.platform.model;

import java.util.List;

/**
 * 创建任务的结果。
 *
 * @param waylineValidityCheckCodes 航线校验提示码，为空表示航线可直接执行
 */
public record TaskCreateResultView(String uuid, List<Integer> waylineValidityCheckCodes) {
}
