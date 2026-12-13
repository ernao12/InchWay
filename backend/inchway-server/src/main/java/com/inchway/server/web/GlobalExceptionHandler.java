package com.inchway.server.web;

import cn.dev33.satoken.exception.NotLoginException;
import cn.dev33.satoken.exception.NotPermissionException;
import cn.dev33.satoken.exception.NotRoleException;
import com.inchway.common.api.ApiResponse;
import com.inchway.common.api.BizException;
import com.inchway.common.api.ErrorCode;
import com.fasterxml.jackson.databind.JsonMappingException;
import com.fasterxml.jackson.databind.exc.InvalidFormatException;
import jakarta.validation.ConstraintViolation;
import java.util.Arrays;
import java.util.stream.Collectors;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.http.ResponseEntity;
import org.springframework.http.converter.HttpMessageNotReadableException;
import org.springframework.validation.FieldError;
import org.springframework.web.bind.MethodArgumentNotValidException;
import org.springframework.web.bind.MissingRequestHeaderException;
import org.springframework.web.bind.MissingServletRequestParameterException;
import org.springframework.web.multipart.MaxUploadSizeExceededException;
import org.springframework.web.multipart.support.MissingServletRequestPartException;
import org.springframework.web.bind.annotation.ExceptionHandler;
import org.springframework.web.bind.annotation.RestControllerAdvice;
import org.springframework.web.method.annotation.MethodArgumentTypeMismatchException;
import org.springframework.web.servlet.resource.NoResourceFoundException;

/**
 * 把异常统一转成 {@code {code, message, data, traceId}}（规划 §4.6）。系统错误不向客户端暴露细节；
 * 参数错误的提示用中文写明是哪个参数，不带框架原文和 Java 类名（测试说明 TC-M01-15）。
 */
@RestControllerAdvice
public class GlobalExceptionHandler {

    private static final Logger log = LoggerFactory.getLogger(GlobalExceptionHandler.class);

    @ExceptionHandler(BizException.class)
    public ResponseEntity<ApiResponse<Void>> handleBiz(BizException e) {
        return respond(e.errorCode(), e.getMessage());
    }

    /** 本项目的校验代码抛的 IllegalArgumentException 带中文提示（如坐标越界、坐标系不认识），原样返回。 */
    @ExceptionHandler(IllegalArgumentException.class)
    public ResponseEntity<ApiResponse<Void>> handleIllegalArgument(IllegalArgumentException e) {
        return respond(ErrorCode.PARAM_INVALID, e.getMessage());
    }

    @ExceptionHandler(MethodArgumentTypeMismatchException.class)
    public ResponseEntity<ApiResponse<Void>> handleTypeMismatch(MethodArgumentTypeMismatchException e) {
        return respond(ErrorCode.PARAM_INVALID, "参数 " + e.getName() + " 的格式不对");
    }

    @ExceptionHandler(MissingServletRequestParameterException.class)
    public ResponseEntity<ApiResponse<Void>> handleMissingParam(MissingServletRequestParameterException e) {
        return respond(ErrorCode.PARAM_INVALID, "缺少参数 " + e.getParameterName());
    }

    @ExceptionHandler(MissingRequestHeaderException.class)
    public ResponseEntity<ApiResponse<Void>> handleMissingHeader(MissingRequestHeaderException e) {
        return respond(ErrorCode.PARAM_INVALID, "缺少请求头 " + e.getHeaderName());
    }

    @ExceptionHandler(MissingServletRequestPartException.class)
    public ResponseEntity<ApiResponse<Void>> handleMissingPart(MissingServletRequestPartException e) {
        return respond(ErrorCode.PARAM_INVALID, "缺少上传的文件 " + e.getRequestPartName());
    }

    /** 请求体不是合法 JSON，或某个字段的类型、枚举取值不对：指出字段名，枚举列出可选值（接口文档里本来就公开）。 */
    @ExceptionHandler(HttpMessageNotReadableException.class)
    public ResponseEntity<ApiResponse<Void>> handleUnreadable(HttpMessageNotReadableException e) {
        return respond(ErrorCode.PARAM_INVALID, unreadableMessage(e));
    }

    @ExceptionHandler(MaxUploadSizeExceededException.class)
    public ResponseEntity<ApiResponse<Void>> handleTooLarge(MaxUploadSizeExceededException e) {
        return respond(ErrorCode.PARAM_INVALID, "照片不能超过 10 MB");
    }

    @ExceptionHandler(MethodArgumentNotValidException.class)
    public ResponseEntity<ApiResponse<Void>> handleInvalidBody(MethodArgumentNotValidException e) {
        FieldError first = e.getBindingResult().getFieldError();
        return respond(ErrorCode.PARAM_INVALID, first == null ? null : fieldMessage(first));
    }

    @ExceptionHandler(NotLoginException.class)
    public ResponseEntity<ApiResponse<Void>> handleNotLogin(NotLoginException e) {
        return respond(ErrorCode.UNAUTHORIZED, null);
    }

    @ExceptionHandler({NotRoleException.class, NotPermissionException.class})
    public ResponseEntity<ApiResponse<Void>> handleForbidden(Exception e) {
        return respond(ErrorCode.FORBIDDEN, null);
    }

    @ExceptionHandler(NoResourceFoundException.class)
    public ResponseEntity<ApiResponse<Void>> handleNotFound(NoResourceFoundException e) {
        return respond(ErrorCode.NOT_FOUND, null);
    }

    @ExceptionHandler(Exception.class)
    public ResponseEntity<ApiResponse<Void>> handleUnexpected(Exception e) {
        log.error("未处理的异常 traceId={}", TraceIdFilter.current(), e);
        return respond(ErrorCode.SYSTEM_ERROR, null);
    }

    /**
     * 校验注解没写自定义提示时，默认提示（按 spring.web.locale 取中文）不带字段名，前面补上字段名；
     * 写了自定义提示的（如“请选择障碍类型”）原样返回。
     */
    static String fieldMessage(FieldError error) {
        String message = error.getDefaultMessage();
        try {
            String template = error.unwrap(ConstraintViolation.class).getMessageTemplate();
            if (template.startsWith("{jakarta.validation.constraints.")
                    || template.startsWith("{org.hibernate.validator.constraints.")) {
                return error.getField() + " " + message;
            }
        } catch (IllegalArgumentException notFromBeanValidation) {
            // 不是 Bean Validation 产生的错误：原样返回
        }
        return message;
    }

    static String unreadableMessage(HttpMessageNotReadableException e) {
        if (e.getCause() instanceof JsonMappingException mapping && !mapping.getPath().isEmpty()) {
            String field = mapping.getPath().stream()
                    .map(ref -> ref.getFieldName() != null ? ref.getFieldName() : "[" + ref.getIndex() + "]")
                    .collect(Collectors.joining(".")).replace(".[", "[");
            if (mapping instanceof InvalidFormatException invalid && invalid.getTargetType() != null
                    && invalid.getTargetType().isEnum()) {
                String allowed = Arrays.stream(invalid.getTargetType().getEnumConstants())
                        .map(c -> ((Enum<?>) c).name()).collect(Collectors.joining("、"));
                return "字段 " + field + " 的取值不对，可选：" + allowed;
            }
            return "字段 " + field + " 的格式不对";
        }
        return "请求体不是合法的 JSON";
    }

    private static ResponseEntity<ApiResponse<Void>> respond(ErrorCode code, String message) {
        return ResponseEntity.status(code.httpStatus())
                .body(ApiResponse.fail(code, message, TraceIdFilter.current()));
    }
}
