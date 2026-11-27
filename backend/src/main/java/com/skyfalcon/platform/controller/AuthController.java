package com.skyfalcon.platform.controller;

import java.util.LinkedHashMap;
import java.util.Map;

import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

/**
 * 骨架阶段返回演示账号；正式登录接入后替换为会话中的真实用户。
 */
@RestController
@RequestMapping("/api/auth")
public class AuthController {

    @GetMapping("/me")
    public Map<String, Object> currentUser() {
        Map<String, Object> user = new LinkedHashMap<>();
        user.put("account", "paas_test");
        user.put("displayName", "演示账号");
        user.put("role", "平台管理员");
        return user;
    }
}
