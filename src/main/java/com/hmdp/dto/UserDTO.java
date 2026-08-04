package com.hmdp.dto;

import lombok.Data;

/**
 * 线程ThreadLocal保存的用户信息
 * */
@Data
public class UserDTO {
    private Long id; //主键
    private String nickName;  //昵称
    private String icon;  //头像图标
}
