package com.inchway.server.media;

import java.time.Duration;
import org.springframework.boot.context.properties.ConfigurationProperties;

/**
 * 对象存储配置（S3 协议，铁律 7）。本地是 RustFS；上云换阿里云 OSS 或腾讯云 COS 时只改这些配置。
 *
 * @param endpoint       S3 内部访问地址（容器部署时填 http://rustfs:9000）
 * @param publicEndpoint S3 预签名对外地址（留空时复用 endpoint；经 Nginx 局域网反代时填 http://<局域网IP>:<端口>）
 * @param region         区域；RustFS 随便填，OSS/COS 填实际区域
 * @param accessKey      访问密钥 ID
 * @param secretKey      访问密钥
 * @param rawBucket      私有桶：原图
 * @param publicBucket   打码后的公开图
 * @param presignTtl     预签名下载链接的有效期
 * @param createBuckets  启动时桶不存在就创建（本地开发用；云上由运维预先建好）
 */
@ConfigurationProperties("inchway.storage")
public record StorageProperties(
        String endpoint,
        String publicEndpoint,
        String region,
        String accessKey,
        String secretKey,
        String rawBucket,
        String publicBucket,
        Duration presignTtl,
        boolean createBuckets) {

    /** 生成预签名下载链接时用的端点；未单独配置对外地址时沿用 endpoint。 */
    public String presignEndpoint() {
        return (publicEndpoint != null && !publicEndpoint.isBlank()) ? publicEndpoint : endpoint;
    }
}
