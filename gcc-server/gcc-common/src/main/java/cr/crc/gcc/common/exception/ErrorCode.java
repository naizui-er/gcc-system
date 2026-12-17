package cr.crc.gcc.common.exception;

import org.springframework.http.HttpStatus;

/**
 * 统一错误码契约
 */
public interface ErrorCode {

    String getCode();

    String getDefaultMessage();

    HttpStatus getHttpStatus();
}
