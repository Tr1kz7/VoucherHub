package com.hmdp.dto;

import lombok.Data;

/**
 * 封装前端发送的json格式的请求登录信息
 * 验证码登录或密码登录
* */
@Data
public class LoginFormDTO {
    private String phone;
    private String code;
    private String password;
}
