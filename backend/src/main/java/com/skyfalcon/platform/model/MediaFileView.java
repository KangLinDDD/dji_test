package com.skyfalcon.platform.model;

/** 媒体库单个文件视图。 */
public record MediaFileView(long fileId, String fileName, String suffix, long size,
                            String mediaType, int typeCode, String createdAt, String deviceSn,
                            String objectKey, String filePath, int width, int height,
                            String imageType, String flightId) {
}
