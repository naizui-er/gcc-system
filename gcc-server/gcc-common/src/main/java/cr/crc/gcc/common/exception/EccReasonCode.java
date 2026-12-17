package cr.crc.gcc.common.exception;

import org.springframework.http.HttpStatus;

/**
 * GCC 标准错误与拒绝原因码字典（对齐 docs/04 第三章）
 * 包含工单/执行校验 11 项、权限与四眼审批 5 项及通用状态码。
 */
public enum EccReasonCode implements ErrorCode {

    OK("OK", "操作成功", HttpStatus.OK),

    // 工单 / 执行校验 11 项
    ERR_TYPE_NOT_ALLOWED("ERR_TYPE_NOT_ALLOWED", "严禁受理的资源供给或非允许指令类型", HttpStatus.UNPROCESSABLE_ENTITY),
    ERR_ACTION_NOT_FOUND("ERR_ACTION_NOT_FOUND", "原子动作不存在", HttpStatus.UNPROCESSABLE_ENTITY),
    ERR_ACTION_VERSION_MISMATCH("ERR_ACTION_VERSION_MISMATCH", "原子动作版本不匹配", HttpStatus.UNPROCESSABLE_ENTITY),
    ERR_TARGET_NOT_IN_SCOPE("ERR_TARGET_NOT_IN_SCOPE", "目标资产不在指定网格或允许范围内", HttpStatus.UNPROCESSABLE_ENTITY),
    ERR_PARAM_SCHEMA("ERR_PARAM_SCHEMA", "请求参数不符合 Schema 校验规范", HttpStatus.UNPROCESSABLE_ENTITY),
    ERR_PERMISSION("ERR_PERMISSION", "无权执行当前操作", HttpStatus.FORBIDDEN),
    ERR_WINDOW_CLOSED("ERR_WINDOW_CLOSED", "当前不在允许的变更维护窗口内", HttpStatus.UNPROCESSABLE_ENTITY),
    ERR_BUSY("ERR_BUSY", "目标资产正处于变更锁或忙状态，请稍后重试", HttpStatus.CONFLICT),
    ERR_IDEMPOTENT_DUPLICATE("ERR_IDEMPOTENT_DUPLICATE", "幂等键重复，工单已受理", HttpStatus.CONFLICT),
    ERR_VERIFY_FAILED("ERR_VERIFY_FAILED", "执行后核验未达标", HttpStatus.UNPROCESSABLE_ENTITY),
    ERR_PLATFORM_UNSUPPORTED("ERR_PLATFORM_UNSUPPORTED", "目标网格平台暂不支持该动作", HttpStatus.UNPROCESSABLE_ENTITY),

    // 权限与四眼审批新增码
    ERR_UNAUTHENTICATED("ERR_UNAUTHENTICATED", "用户未登录或会话已失效", HttpStatus.UNAUTHORIZED),
    ERR_GRID_SCOPE_DENIED("ERR_GRID_SCOPE_DENIED", "越权访问未授权的网格数据域", HttpStatus.FORBIDDEN),
    ERR_APPROVAL_REQUIRED("ERR_APPROVAL_REQUIRED", "高风险操作已生成四眼审批单，等待复核", HttpStatus.ACCEPTED),
    ERR_FOUR_EYES_VIOLATION("ERR_FOUR_EYES_VIOLATION", "违反四眼原则，禁止本人审批本人发起的申请", HttpStatus.FORBIDDEN),
    ERR_SIGNATURE_INVALID("ERR_SIGNATURE_INVALID", "请求签名验签失败", HttpStatus.UNAUTHORIZED),

    // 通用与安全扩展
    ERR_CRYPTO_FAILURE("ERR_CRYPTO_FAILURE", "国密加解密或完整性校验失败", HttpStatus.BAD_REQUEST),
    ERR_BAD_REQUEST("ERR_BAD_REQUEST", "无效的请求", HttpStatus.BAD_REQUEST),
    ERR_INTERNAL("ERR_INTERNAL", "系统内部异常", HttpStatus.INTERNAL_SERVER_ERROR);

    private final String code;
    private final String defaultMessage;
    private final HttpStatus httpStatus;

    EccReasonCode(String code, String defaultMessage, HttpStatus httpStatus) {
        this.code = code;
        this.defaultMessage = defaultMessage;
        this.httpStatus = httpStatus;
    }

    @Override
    public String getCode() {
        return code;
    }

    @Override
    public String getDefaultMessage() {
        return defaultMessage;
    }

    @Override
    public HttpStatus getHttpStatus() {
        return httpStatus;
    }
}
