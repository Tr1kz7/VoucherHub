package com.hmdp.config;

import com.hmdp.dto.Result;
import com.hmdp.exception.BusinessException;
import lombok.extern.slf4j.Slf4j;
import org.springframework.web.bind.annotation.ExceptionHandler;
import org.springframework.web.bind.annotation.RestControllerAdvice;

/**
 * 全局异常处理
 * */
@Slf4j
@RestControllerAdvice
public class WebExceptionAdvice {

    /**
     * 处理可预期的业务异常。
     *
     * 业务异常通常是用户操作导致的失败，例如库存不足、重复提交、资源不存在，
     * 这类消息可以直接返回给前端，方便用户理解失败原因。
     */
    @ExceptionHandler(BusinessException.class)
    public Result handleBusinessException(BusinessException e) {
        log.warn("业务处理失败：{}", e.getMessage());
        return Result.fail(e.getMessage());
    }

    /**
     * 处理参数非法异常。
     *
     * Controller 或 Service 主动发现参数不合法时，统一返回参数错误，
     * 避免每个接口都手写一套参数异常响应。
     */
    @ExceptionHandler(IllegalArgumentException.class)
    public Result handleIllegalArgumentException(IllegalArgumentException e) {
        log.warn("请求参数错误：{}", e.getMessage());
        return Result.fail("请求参数错误：" + e.getMessage());
    }

    /**
     * 处理未知运行时异常。
     *
     * 未知异常不把内部细节暴露给前端，只记录完整日志，防止数据库、Redis、
     * RocketMQ 等内部错误信息泄露到响应体。
     */
    @ExceptionHandler(RuntimeException.class)
    public Result handleRuntimeException(RuntimeException e) {
        log.error(e.toString(), e);
        return Result.fail("服务器异常");
    }
}
