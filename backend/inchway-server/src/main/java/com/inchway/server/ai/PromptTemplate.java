package com.inchway.server.ai;

import java.io.IOException;
import java.io.InputStream;
import java.io.UncheckedIOException;
import java.nio.charset.StandardCharsets;
import java.util.List;
import java.util.stream.Collectors;

/**
 * 识别提示词（规划 §6.1.2 提示词版本管理）。模板在 classpath 的 prompts/recognize-v{版本}.txt，
 * 分类字典在运行时注入 {{TYPES}}；Python 服务读同一个文件，保证两条路径行为一致。
 */
public final class PromptTemplate {

    public static final String VERSION = "v1";

    private final String template;

    private PromptTemplate(String template) {
        this.template = template;
    }

    public static PromptTemplate load() {
        String path = "prompts/recognize-" + VERSION + ".txt";
        try (InputStream in = PromptTemplate.class.getClassLoader().getResourceAsStream(path)) {
            if (in == null) {
                throw new IllegalStateException("找不到提示词模板 " + path);
            }
            return new PromptTemplate(new String(in.readAllBytes(), StandardCharsets.UTF_8));
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        }
    }

    public String systemPrompt(List<RecognitionRequest.TypeOption> taxonomy) {
        String types = taxonomy.stream()
                .map(t -> "- " + t.code() + " " + t.name() + (t.example() == null || "—".equals(t.example())
                        ? "" : "（例：" + t.example() + "）"))
                .collect(Collectors.joining("\n"));
        return template.replace("{{TYPES}}", types);
    }
}
