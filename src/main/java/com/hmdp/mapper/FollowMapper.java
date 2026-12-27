package com.hmdp.mapper;

import com.baomidou.mybatisplus.core.metadata.IPage;
import com.hmdp.dto.FollowCounts;
import com.hmdp.dto.UserDTO;
import com.hmdp.entity.Follow;
import com.baomidou.mybatisplus.core.mapper.BaseMapper;
import org.apache.ibatis.annotations.Param;
import org.apache.ibatis.annotations.Select;

/**
 * <p>
 *  Mapper 接口
 * </p>
 *
 * @author 虎哥
 * @since 2021-12-22
 */
public interface FollowMapper extends BaseMapper<Follow> {
    // 相同的关注关系可能有多条历史记录，只保留最近一次作为列表的排序依据。
    String FOLLOWING_USERS = " FROM tb_user u JOIN (SELECT follow_user_id AS related_id, MAX(id) AS relation_id "
            + "FROM tb_follow WHERE user_id = #{userId} GROUP BY follow_user_id) f ON f.related_id = u.id";
    String FOLLOWER_USERS = " FROM tb_user u JOIN (SELECT user_id AS related_id, MAX(id) AS relation_id "
            + "FROM tb_follow WHERE follow_user_id = #{userId} GROUP BY user_id) f ON f.related_id = u.id";

    @Select("SELECT u.id, u.nick_name AS nickName, u.icon" + FOLLOWING_USERS + " ORDER BY f.relation_id DESC")
    IPage<UserDTO> selectFollowing(IPage<UserDTO> page, @Param("userId") long userId);

    @Select("SELECT u.id, u.nick_name AS nickName, u.icon" + FOLLOWER_USERS + " ORDER BY f.relation_id DESC")
    IPage<UserDTO> selectFollowers(IPage<UserDTO> page, @Param("userId") long userId);

    @Select("SELECT (SELECT COUNT(*)" + FOLLOWING_USERS + ") AS `following`, "
            + "(SELECT COUNT(*)" + FOLLOWER_USERS + ") AS `followers`")
    FollowCounts selectFollowCounts(@Param("userId") long userId);
}
