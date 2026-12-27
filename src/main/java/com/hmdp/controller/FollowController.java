package com.hmdp.controller;


import com.hmdp.dto.Result;
import com.hmdp.service.IFollowService;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.web.bind.annotation.*;

/**
 * <p>
 *  前端控制器
 * </p>
 *
 * @author 虎哥
 * @since 2021-12-22
 */
@RestController
@RequestMapping("/follow")
public class FollowController {

    @Autowired
    private IFollowService followService;


    @PutMapping("/{id}/{isFollow}")
    public Result follow(@PathVariable("id") Long followUserId, @PathVariable("isFollow") Boolean isFollow){
        return followService.follow(followUserId,isFollow);
    }

    @GetMapping("/or/not/{id}")
    public Result isFollow(@PathVariable("id") Long followUserId){
        return followService.isFollow(followUserId);
    }

    @GetMapping("/common/{id}")
    public Result common(@PathVariable("id") Long id){
        return followService.followCommons(id);
    }

    /**
     * 返回个人主页展示的关注和粉丝人数。
     */
    @GetMapping("/counts/{id}")
    public Result counts(@PathVariable("id") long userId) {
        return followService.followCounts(userId);
    }

    /**
     * 分页查询该用户关注的人。
     */
    @GetMapping("/following/{id}")
    public Result following(@PathVariable("id") long userId,
                            @RequestParam(defaultValue = "1") int current) {
        return followService.followList(userId, false, current);
    }

    /**
     * 分页查询关注该用户的人。
     */
    @GetMapping("/followers/{id}")
    public Result followers(@PathVariable("id") long userId,
                            @RequestParam(defaultValue = "1") int current) {
        return followService.followList(userId, true, current);
    }
}
