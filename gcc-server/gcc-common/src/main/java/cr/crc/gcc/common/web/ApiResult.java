package cr.crc.gcc.common.web;

import cr.crc.gcc.common.exception.EccReasonCode;
import cr.crc.gcc.common.exception.ErrorCode;
import org.slf4j.MDC;

import java.time.Instant;
import java.util.UUID;

/**
 * 全局统一响应体（对齐 docs/04 第二章：{ code, message, data, requestId }）
 */
public record ApiResult<T>(
        String code,
        String message,
        T data,
        String requestId,
        Instant timestamp
) {

    public static final String MDC_REQUEST_ID = "requestId";

    public static <T> ApiResult<T> ok() {
        return ok(null);
    }

    public static <T> ApiResult<T> ok(T data) {
        return new ApiResult<>(
                EccReasonCode.OK.getCode(),
                EccReasonCode.OK.getDefaultMessage(),
                data,
                resolveRequestId(),
                Instant.now()
        );
    }

    public static <T> ApiResult<T> fail(ErrorCode errorCode) {
        return fail(errorCode, errorCode.getDefaultMessage(), null);
    }

    public static <T> ApiResult<T> fail(ErrorCode errorCode, String message) {
        return fail(errorCode, message, null);
    }

    public static <T> ApiResult<T> fail(ErrorCode errorCode, String message, T data) {
        return new ApiResult<>(
                errorCode.getCode(),
                message,
                data,
                resolveRequestId(),
                Instant.now()
        );
    }

    public static <T> ApiResult<T> fail(String code, String message) {
        return new ApiResult<>(code, message, null, resolveRequestId(), Instant.now());
    }

    private static String resolveRequestId() {
        String id = MDC.get(MDC_REQUEST_ID);
        return (id != null && !id.isBlank()) ? id : UUID.randomUUID().toString();
    }
}
