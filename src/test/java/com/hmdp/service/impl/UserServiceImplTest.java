package com.hmdp.service.impl;

import com.hmdp.dto.Result;
import com.hmdp.dto.UserDTO;
import com.hmdp.utils.UserHolder;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.springframework.data.redis.core.StringRedisTemplate;

import static com.hmdp.constant.RedisConstants.LOGIN_USER_KEY;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;

class UserServiceImplTest {

    @AfterEach
    void tearDown() {
        UserHolder.removeUser();
    }

    @Test
    void logoutDeletesTokenFromRedisAndClearsCurrentUser() {
        StringRedisTemplate stringRedisTemplate = mock(StringRedisTemplate.class);
        UserServiceImpl userService = new UserServiceImpl();
        userService.stringRedisTemplate = stringRedisTemplate;
        UserHolder.saveUser(new UserDTO());

        Result result = userService.logout("token123");

        assertTrue(result.getSuccess());
        assertNull(UserHolder.getUser());
        verify(stringRedisTemplate).delete(LOGIN_USER_KEY + "token123");
    }

    @Test
    void logoutFailsWhenTokenIsBlank() {
        StringRedisTemplate stringRedisTemplate = mock(StringRedisTemplate.class);
        UserServiceImpl userService = new UserServiceImpl();
        userService.stringRedisTemplate = stringRedisTemplate;

        Result result = userService.logout("");

        assertFalse(result.getSuccess());
        assertNull(UserHolder.getUser());
        verifyNoInteractions(stringRedisTemplate);
    }
}
