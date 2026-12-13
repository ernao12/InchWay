package com.inchway.server.place;

import java.time.Duration;
import org.springframework.boot.context.properties.ConfigurationProperties;

/**
 * 高德 Web服务（规划 §7.4 路线页按地名搜终点）。Key 只在后端用，不进前端代码。
 *
 * @param serviceKey Web服务 Key（deploy/.env 的 AMAP_SERVICE_KEY）
 * @param city       输入提示限定的城市，试点在北京
 * @param baseUrl    接口地址
 * @param timeout    单次调用超时
 */
@ConfigurationProperties("inchway.amap")
public record AmapProperties(String serviceKey, String city, String baseUrl, Duration timeout) {

    public boolean configured() {
        return serviceKey != null && !serviceKey.isBlank();
    }
}
