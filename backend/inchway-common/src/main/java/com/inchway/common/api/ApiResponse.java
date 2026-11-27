package com.inchway.common.api;

import java.util.Objects;

/**
 * 统一响应 {@code {code, message, data, traceId}}（规划 §4.6）。
 *
 * @param code    错误码，成功为 {@code 00000}
 * @param message 提示信息
 * @param data    业务数据，失败时为 null
 * @param traceId 请求追踪号，由服务端的过滤器生成并写入响应头 {@code X-Trace-Id}
 * @param <T>     业务数据类型
 */
public record ApiResponse<T>(String code, String message, T data, String traceId) {

    public ApiResponse {
        Objects.requireNonNull(code, "code");
        Objects.requireNonNull(message, "message");
    }

    public static <T> ApiResponse<T> ok(T data, String traceId) {
        return new ApiResponse<>(ErrorCode.SUCCESS.code(), ErrorCode.SUCCESS.defaultMessage(), data, traceId);
    }

    public static <T> ApiResponse<T> fail(ErrorCode error, String message, String traceId) {
        Objects.requireNonNull(error, "error");
        String msg = message == null || message.isBlank() ? error.defaultMessage() : message;
        return new ApiResponse<>(error.code(), msg, null, traceId);
    }

    public boolean isSuccess() {
        return ErrorCode.SUCCESS.code().equals(code);
    }
}
