package com.inchway.server.config;

import com.inchway.server.media.S3ObjectStorage;
import com.inchway.server.media.StorageProperties;
import java.net.URI;
import java.util.List;
import org.springframework.boot.ApplicationRunner;
import org.springframework.boot.context.properties.EnableConfigurationProperties;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import software.amazon.awssdk.auth.credentials.AnonymousCredentialsProvider;
import software.amazon.awssdk.auth.credentials.AwsBasicCredentials;
import software.amazon.awssdk.auth.credentials.AwsCredentialsProvider;
import software.amazon.awssdk.auth.credentials.StaticCredentialsProvider;
import software.amazon.awssdk.core.checksums.RequestChecksumCalculation;
import software.amazon.awssdk.core.checksums.ResponseChecksumValidation;
import software.amazon.awssdk.regions.Region;
import software.amazon.awssdk.services.s3.S3Client;
import software.amazon.awssdk.services.s3.S3Configuration;
import software.amazon.awssdk.services.s3.presigner.S3Presigner;

/**
 * S3 客户端。RustFS 等 S3 兼容存储要用路径风格地址（http://host:9000/bucket/key）；
 * AWS SDK 2.30 起默认给每个请求算 CRC 校验和，部分兼容存储不支持，这里改为按需。
 */
@Configuration(proxyBeanMethods = false)
@EnableConfigurationProperties(StorageProperties.class)
public class StorageConfig {

    @Bean(destroyMethod = "close")
    public S3Client s3Client(StorageProperties p) {
        return S3Client.builder()
                .endpointOverride(URI.create(p.endpoint()))
                .region(Region.of(p.region()))
                .credentialsProvider(credentials(p))
                .forcePathStyle(true)
                .requestChecksumCalculation(RequestChecksumCalculation.WHEN_REQUIRED)
                .responseChecksumValidation(ResponseChecksumValidation.WHEN_REQUIRED)
                .build();
    }

    @Bean(destroyMethod = "close")
    public S3Presigner s3Presigner(StorageProperties p) {
        return S3Presigner.builder()
                .endpointOverride(URI.create(p.presignEndpoint()))
                .region(Region.of(p.region()))
                .credentialsProvider(credentials(p))
                .serviceConfiguration(S3Configuration.builder().pathStyleAccessEnabled(true).build())
                .build();
    }

    @Bean
    public S3ObjectStorage objectStorage(S3Client s3, S3Presigner presigner) {
        return new S3ObjectStorage(s3, presigner);
    }

    @Bean
    public ApplicationRunner bucketInitializer(StorageProperties p, S3ObjectStorage storage) {
        return args -> {
            if (p.createBuckets()) {
                storage.ensureBuckets(List.of(p.rawBucket(), p.publicBucket()));
            }
        };
    }

    /** 没配置密钥时（如 CI）用匿名凭证，客户端照样能创建，真正访问存储时才会报错。 */
    private static AwsCredentialsProvider credentials(StorageProperties p) {
        if (p.accessKey() == null || p.accessKey().isBlank() || p.secretKey() == null || p.secretKey().isBlank()) {
            return AnonymousCredentialsProvider.create();
        }
        return StaticCredentialsProvider.create(AwsBasicCredentials.create(p.accessKey(), p.secretKey()));
    }
}
