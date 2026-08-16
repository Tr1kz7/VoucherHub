package com.hmdp.config;

import com.hmdp.dto.Result;
import com.hmdp.exception.BusinessException;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;

class WebExceptionAdviceTest {

    private final WebExceptionAdvice advice = new WebExceptionAdvice();

    @Test
    void handleBusinessExceptionReturnsBusinessMessage() {
        Result result = advice.handleBusinessException(new BusinessException("库存不足"));

        assertFalse(result.getSuccess());
        assertEquals("库存不足", result.getErrorMsg());
    }

    @Test
    void handleIllegalArgumentExceptionReturnsParameterMessage() {
        Result result = advice.handleIllegalArgumentException(new IllegalArgumentException("id不能为空"));

        assertFalse(result.getSuccess());
        assertEquals("请求参数错误：id不能为空", result.getErrorMsg());
    }

    @Test
    void handleRuntimeExceptionHidesInternalMessage() {
        Result result = advice.handleRuntimeException(new RuntimeException("数据库连接密码错误"));

        assertFalse(result.getSuccess());
        assertEquals("服务器异常", result.getErrorMsg());
    }
}
