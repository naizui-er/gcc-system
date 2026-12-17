package cr.crc.gcc.common.web;

import cr.crc.gcc.common.exception.BusinessException;
import cr.crc.gcc.common.exception.EccReasonCode;
import cr.crc.gcc.common.exception.ErrorCode;
import jakarta.validation.ConstraintViolationException;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.http.ResponseEntity;
import org.springframework.http.converter.HttpMessageNotReadableException;
import org.springframework.security.access.AccessDeniedException;
import org.springframework.security.core.AuthenticationException;
import org.springframework.validation.FieldError;
import org.springframework.web.bind.MethodArgumentNotValidException;
import org.springframework.web.bind.annotation.ExceptionHandler;
import org.springframework.web.bind.annotation.RestControllerAdvice;

import java.util.stream.Collectors;

/**
 * 全局异常处理器：统一映射 EccReasonCode 与 IAM 权限错误码。
 */
@RestControllerAdvice
public class GlobalExceptionHandler {

    private static final Logger log = LoggerFactory.getLogger(GlobalExceptionHandler.class);

    @ExceptionHandler(BusinessException.class)
    public ResponseEntity<ApiResult<Object>> handleBusinessException(BusinessException ex) {
        ErrorCode errorCode = ex.getErrorCode();
        log.warn("Business exception [{}]: {}", errorCode.getCode(), ex.getMessage());
        return ResponseEntity
                .status(errorCode.getHttpStatus())
                .body(ApiResult.fail(errorCode, ex.getMessage(), ex.getData()));
    }

    @ExceptionHandler(MethodArgumentNotValidException.class)
    public ResponseEntity<ApiResult<Void>> handleValidation(MethodArgumentNotValidException ex) {
        String detail = ex.getBindingResult().getFieldErrors().stream()
                .map(this::formatFieldError)
                .collect(Collectors.joining("; "));
        EccReasonCode code = EccReasonCode.ERR_PARAM_SCHEMA;
        return ResponseEntity
                .status(code.getHttpStatus())
                .body(ApiResult.fail(code, detail.isBlank() ? code.getDefaultMessage() : detail));
    }

    @ExceptionHandler(ConstraintViolationException.class)
    public ResponseEntity<ApiResult<Void>> handleConstraintViolation(ConstraintViolationException ex) {
        EccReasonCode code = EccReasonCode.ERR_PARAM_SCHEMA;
        return ResponseEntity
                .status(code.getHttpStatus())
                .body(ApiResult.fail(code, ex.getMessage()));
    }

    @ExceptionHandler(HttpMessageNotReadableException.class)
    public ResponseEntity<ApiResult<Void>> handleNotReadable(HttpMessageNotReadableException ex) {
        EccReasonCode code = EccReasonCode.ERR_BAD_REQUEST;
        return ResponseEntity
                .status(code.getHttpStatus())
                .body(ApiResult.fail(code, "请求体 JSON 格式错误或缺少必填字段"));
    }

    @ExceptionHandler(AuthenticationException.class)
    public ResponseEntity<ApiResult<Void>> handleAuthentication(AuthenticationException ex) {
        EccReasonCode code = EccReasonCode.ERR_UNAUTHENTICATED;
        return ResponseEntity
                .status(code.getHttpStatus())
                .body(ApiResult.fail(code, code.getDefaultMessage()));
    }

    @ExceptionHandler(AccessDeniedException.class)
    public ResponseEntity<ApiResult<Void>> handleAccessDenied(AccessDeniedException ex) {
        EccReasonCode code = EccReasonCode.ERR_PERMISSION;
        return ResponseEntity
                .status(code.getHttpStatus())
                .body(ApiResult.fail(code, code.getDefaultMessage()));
    }

    @ExceptionHandler(Exception.class)
    public ResponseEntity<ApiResult<Void>> handleUnexpected(Exception ex) {
        log.error("Unhandled internal exception", ex);
        EccReasonCode code = EccReasonCode.ERR_INTERNAL;
        return ResponseEntity
                .status(code.getHttpStatus())
                .body(ApiResult.fail(code, code.getDefaultMessage()));
    }

    private String formatFieldError(FieldError error) {
        return error.getField() + ": " + (error.getDefaultMessage() == null ? "invalid" : error.getDefaultMessage());
    }
}
