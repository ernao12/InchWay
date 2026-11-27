package com.inchway.server.media;

import java.net.URL;
import java.time.Duration;

/** 对象存储端口：业务代码只依赖这个接口，实现走 S3 协议（{@link S3ObjectStorage}）。 */
public interface ObjectStorage {

    void put(String bucket, String key, byte[] content, String contentType);

    byte[] get(String bucket, String key);

    boolean exists(String bucket, String key);

    void delete(String bucket, String key);

    /** 生成有时效的下载链接（审核员查看原图、前端展示打码图）。 */
    URL presignGet(String bucket, String key, Duration ttl);
}
