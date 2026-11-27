package com.inchway.server.media;

/**
 * 存进对象存储的一张照片，对应 report_media 表的一行。
 *
 * @param bucket      所在的桶
 * @param key         对象键
 * @param contentType 实际的图片类型（按文件内容判断，不信客户端声明）
 * @param sizeBytes   字节数
 * @param width       宽（像素）
 * @param height      高（像素）
 */
public record StoredMedia(String bucket, String key, String contentType, long sizeBytes, int width, int height) {
}
