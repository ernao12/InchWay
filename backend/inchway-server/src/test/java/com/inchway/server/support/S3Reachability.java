package com.inchway.server.support;

import java.net.HttpURLConnection;
import java.net.URI;

/**
 * 判断本地 RustFS 是否可用：请求它的 /health 并要求返回 200。只看端口能否连上不够，
 * Windows 把端口划进保留范围时，系统组件也会在那个端口上应答（2026-11-26 遇到过）。
 * 不校验密钥：密钥错误应该让测试失败，而不是被跳过。
 */
public final class S3Reachability {

    private S3Reachability() {
    }

    public static boolean reachable() {
        String endpoint = DbSettings.get().env("S3_ENDPOINT", "http://localhost:19000");
        try {
            HttpURLConnection c = (HttpURLConnection) URI.create(endpoint + "/health").toURL().openConnection();
            c.setConnectTimeout(2000);
            c.setReadTimeout(2000);
            int status = c.getResponseCode();
            c.disconnect();
            return status == 200;
        } catch (Exception e) {
            return false;
        }
    }
}
