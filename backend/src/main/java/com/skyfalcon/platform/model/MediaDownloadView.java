package com.skyfalcon.platform.model;

/** 媒体下载地址（由 SDK 生成，通常带时效）。 */
public record MediaDownloadView(Long fileId, String objectKey, String url) {
}
