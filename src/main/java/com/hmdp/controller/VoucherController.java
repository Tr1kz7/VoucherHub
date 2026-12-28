package com.hmdp.controller;


import com.hmdp.dto.Result;
import com.hmdp.entity.Voucher;
import com.hmdp.service.IVoucherService;
import org.springframework.web.bind.annotation.*;

import javax.annotation.Resource;
import javax.servlet.http.HttpServletResponse;

/**
 * <p>
 *  前端控制器
 * </p>
 *
 * @author 虎哥
 * @since 2021-12-22
 */
@RestController
@RequestMapping("/voucher")
public class VoucherController {

    @Resource
    private IVoucherService voucherService;

    /**
     * 新增普通券
     * @param voucher 优惠券信息
     * @return 优惠券id
     */
    @PostMapping
    public Result addVoucher(@RequestBody Voucher voucher) {
        if (voucher.getStock() != null && voucher.getStock() < 0) {
            return Result.fail("优惠券库存不能小于零");
        }
        voucher.setType(0).setNormalStock(voucher.getStock());
        voucherService.save(voucher);
        return Result.ok(voucher.getId());
    }

    /**
     * 新增秒杀券
     * @param voucher 优惠券信息，包含秒杀信息
     * @return 优惠券id
     */
    @PostMapping("seckill")
    public Result addSeckillVoucher(@RequestBody Voucher voucher) {
        if (voucher.getStock() == null || voucher.getStock() < 0 || voucher.getBeginTime() == null
                || voucher.getEndTime() == null || !voucher.getBeginTime().isBefore(voucher.getEndTime())) {
            return Result.fail("请填写非负库存和有效的秒杀起止时间");
        }
        voucherService.addSeckillVoucher(voucher);
        return Result.ok(voucher.getId());
    }

    /**
     * 查询店铺的优惠券列表
     * @param shopId 店铺id
     * @return 优惠券列表
     */
    @GetMapping("/list/{shopId}")
    public Result queryVoucherOfShop(@PathVariable("shopId") Long shopId, HttpServletResponse response) {
        response.setHeader("Cache-Control", "private, no-store");
        return voucherService.queryVoucherOfShop(shopId);
    }
}
