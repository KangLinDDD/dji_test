package com.skyfalcon.platform.controller;

import com.skyfalcon.platform.model.DashboardOverview;
import com.skyfalcon.platform.service.DeviceSdkService;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

@RestController
@RequestMapping("/api/dashboard")
public class DashboardController {

    private final DeviceSdkService deviceSdkService;

    public DashboardController(DeviceSdkService deviceSdkService) {
        this.deviceSdkService = deviceSdkService;
    }

    /** 机场、飞机在线离线统计 + 设备实时位置。数据直接来自 FlightHub SDK。 */
    @GetMapping("/overview")
    public DashboardOverview overview() {
        return deviceSdkService.overview();
    }
}
