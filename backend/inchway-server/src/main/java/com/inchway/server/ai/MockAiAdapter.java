package com.inchway.server.ai;

/**
 * 模拟模式：不调用大模型，返回固定结果。没有 API Key 时本地演示、自动化测试用；
 * 界面和日志里都会显示 provider = mock，不会被误当成真实识别结果。
 */
public final class MockAiAdapter implements AiRecognitionPort {

    private final AiProperties.Mock mock;

    public MockAiAdapter(AiProperties.Mock mock) {
        this.mock = mock;
    }

    @Override
    public RecognitionResult recognize(RecognitionRequest request) {
        return new RecognitionResult(true, mock.obstacleProb(), mock.typeCode(), mock.severity(),
                "模拟识别结果（未接入大模型）", "mock", "mock", PromptTemplate.VERSION);
    }
}
