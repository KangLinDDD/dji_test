package com.skyfalcon.platform.config;

import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.stereotype.Component;

/**
 * DJI FlightHub Cloud API 2 SDK 连接参数。默认指向本机已部署的底座。
 */
@Component
@ConfigurationProperties(prefix = "skyfalcon.sdk")
public class SdkProperties {

    /** 是否启用 SDK 接入。关闭时看板会展示 DISABLED 状态。 */
    private boolean enabled = true;

    private String address = "39.97.68.141";

    private String port = "30812";

    /** 调用底座 OpenAPI 时使用的用户 ID。 */
    private String userId = "paas_test";

    private String notificationServerAddress =
            "ws://39.97.68.141:30812/openapi/v0.9/notification/ws/v1/notifications";

    private String logLevel = "info";

    /** SDK 原生日志是否输出到控制台。默认关闭，避免污染服务日志。 */
    private boolean logToConsole = false;

    /** SDK 原生日志文件路径，自动轮转。 */
    private String logFilePath = "logs/flighthub-sdk.log";

    /** 设备列表轮询间隔。 */
    private long refreshIntervalMs = 10_000L;

    /** 单次获取设备列表的超时时间。 */
    private long deviceListTimeoutMs = 20_000L;

    /** SDK 初始化失败后的重试间隔。 */
    private long initRetryMs = 30_000L;

    public boolean isEnabled() {
        return enabled;
    }

    public void setEnabled(boolean enabled) {
        this.enabled = enabled;
    }

    public String getAddress() {
        return address;
    }

    public void setAddress(String address) {
        this.address = address;
    }

    public String getPort() {
        return port;
    }

    public void setPort(String port) {
        this.port = port;
    }

    public String getUserId() {
        return userId;
    }

    public void setUserId(String userId) {
        this.userId = userId;
    }

    public String getNotificationServerAddress() {
        return notificationServerAddress;
    }

    public void setNotificationServerAddress(String notificationServerAddress) {
        this.notificationServerAddress = notificationServerAddress;
    }

    public String getLogLevel() {
        return logLevel;
    }

    public void setLogLevel(String logLevel) {
        this.logLevel = logLevel;
    }

    public boolean isLogToConsole() {
        return logToConsole;
    }

    public void setLogToConsole(boolean logToConsole) {
        this.logToConsole = logToConsole;
    }

    public String getLogFilePath() {
        return logFilePath;
    }

    public void setLogFilePath(String logFilePath) {
        this.logFilePath = logFilePath;
    }

    public long getRefreshIntervalMs() {
        return refreshIntervalMs;
    }

    public void setRefreshIntervalMs(long refreshIntervalMs) {
        this.refreshIntervalMs = refreshIntervalMs;
    }

    public long getDeviceListTimeoutMs() {
        return deviceListTimeoutMs;
    }

    public void setDeviceListTimeoutMs(long deviceListTimeoutMs) {
        this.deviceListTimeoutMs = deviceListTimeoutMs;
    }

    public long getInitRetryMs() {
        return initRetryMs;
    }

    public void setInitRetryMs(long initRetryMs) {
        this.initRetryMs = initRetryMs;
    }
}
