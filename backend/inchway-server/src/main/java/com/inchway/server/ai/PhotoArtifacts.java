package com.inchway.server.ai;

/**
 * Python AI 服务顺带产出的照片处理结果（规划 §4.9）：打码并去掉 EXIF 的 JPEG，以及 64 位感知哈希。
 * 只有 Python 服务给；mock 和 Java 直连不做打码，没有这一项。
 *
 * @param redactedJpeg 打码后的 JPEG
 * @param phash        64 位 pHash（按无符号位模式存成 long），汉明距离 ≤ 8 视为相似图片
 */
public record PhotoArtifacts(byte[] redactedJpeg, Long phash) {
}
