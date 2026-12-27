package com.hmdp.dto;

import lombok.Data;

/**
 * 个人主页展示的关注人数和粉丝人数。
 */
@Data
public class FollowCounts {
    private long following;
    private long followers;
}
