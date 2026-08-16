package com.hmdp.exception;

/**
 * 业务异常。
 *
 * 用于表达库存不足、重复操作、资源不存在等可预期的业务失败。
 * 这类异常的 message 可以安全返回给前端，不应该被统一包装成“服务器异常”。
 */
public class BusinessException extends RuntimeException {

    public BusinessException(String message) {
        super(message);
    }
}
