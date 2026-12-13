package com.inchway.server.ai;

/**
 * AI 识别端口（规划 §4.9）：Python 服务、Java 直连、模拟三种实现，由 {@link AiConfig} 按模式选择。
 * 实现失败时抛异常；调用方负责把草稿标为 AI_FAILED，上报本身永远不失败。
 */
public interface AiRecognitionPort {

    RecognitionResult recognize(RecognitionRequest request);
}
