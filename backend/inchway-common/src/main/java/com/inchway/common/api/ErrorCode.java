package com.inchway.common.api;

/**
 * 错误码（规划 §4.6，参照《阿里巴巴 Java 开发手册》）：
 * {@code 00000} 成功；{@code A} 开头为用户端错误，{@code B} 开头为系统错误，{@code C} 开头为第三方服务错误。
 *
 * <p>{@link #httpStatus()} 是建议的 HTTP 状态码，由服务端的全局异常处理使用。
 */
public enum ErrorCode {
    SUCCESS("00000", "成功", 200),

    ACCOUNT_DISABLED("A0202", "账号已停用", 403),
    LOGIN_FAILED("A0210", "用户名或密码错误", 401),
    PARAM_INVALID("A0400", "请求参数错误", 400),
    UNAUTHORIZED("A0301", "未登录或登录已过期", 401),
    FORBIDDEN("A0312", "没有访问权限", 403),
    CONSENT_REQUIRED_HELP("A0313", "需要先同意“求助与位置共享”", 403),
    CONSENT_REQUIRED_PROFILE("A0314", "需要先同意“残障状况与出行画像”", 403),
    NOT_FOUND("A0404", "资源不存在", 404),
    IDEMPOTENCY_CONFLICT("A0506", "重复请求", 409),
    CONSENT_IN_USE("A0507", "求助进行中，结束后才能撤回同意", 409),

    SYSTEM_ERROR("B0001", "系统执行出错", 500),

    THIRD_PARTY_ERROR("C0001", "调用第三方服务出错", 502),
    LLM_FAILED("C0300", "大模型调用失败", 502);

    private final String code;
    private final String defaultMessage;
    private final int httpStatus;

    ErrorCode(String code, String defaultMessage, int httpStatus) {
        this.code = code;
        this.defaultMessage = defaultMessage;
        this.httpStatus = httpStatus;
    }

    public String code() {
        return code;
    }

    public String defaultMessage() {
        return defaultMessage;
    }

    public int httpStatus() {
        return httpStatus;
    }
}
