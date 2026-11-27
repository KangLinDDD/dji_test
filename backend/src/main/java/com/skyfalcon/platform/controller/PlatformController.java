package com.skyfalcon.platform.controller;

import java.time.OffsetDateTime;
import java.util.LinkedHashMap;
import java.util.Map;

import com.skyfalcon.platform.service.PlatformInfoService;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

@RestController
@RequestMapping("/api")
public class PlatformController {

    private final PlatformInfoService platformInfoService;

    public PlatformController(PlatformInfoService platformInfoService) {
        this.platformInfoService = platformInfoService;
    }

    @GetMapping("/platform/info")
    public Map<String, Object> platformInfo() {
        return platformInfoService.describe();
    }

    @GetMapping("/health")
    public Map<String, Object> health() {
        Map<String, Object> body = new LinkedHashMap<>();
        body.put("status", "ok");
        body.put("service", "skyfalcon-platform");
        body.put("timestamp", OffsetDateTime.now().toString());
        return body;
    }
}
