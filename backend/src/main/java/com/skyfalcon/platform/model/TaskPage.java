package com.skyfalcon.platform.model;

import java.util.List;

public record TaskPage(int page, int pageSize, int total, List<TaskView> items) {
}
