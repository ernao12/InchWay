package com.inchway.server.ai;

import java.util.List;
import java.util.Objects;

/**
 * 一次识别请求。分类字典在运行时从数据库读出后传进来，注入提示词（规划 §4.9：两条路径共用同一份字典）。
 *
 * @param image       图片内容
 * @param contentType image/jpeg 或 image/png
 * @param taxonomy    可选的障碍类型
 */
public record RecognitionRequest(byte[] image, String contentType, List<TypeOption> taxonomy) {

    public RecognitionRequest {
        Objects.requireNonNull(image, "image");
        Objects.requireNonNull(contentType, "contentType");
        taxonomy = List.copyOf(taxonomy);
    }

    /** 提示词里列出的一个类型。 */
    public record TypeOption(String code, String name, String example) {
    }
}
