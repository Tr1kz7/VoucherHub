package com.hmdp.controller;


import com.hmdp.dto.Result;
import com.hmdp.service.IVoucherOrderService;
import com.hmdp.service.impl.VoucherReturnService;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

import javax.servlet.http.HttpServletResponse;

/**
 * <p>
 *  前端控制器
 * </p>
 *
 * @author 虎哥
 * @since 2021-12-22
 */
/*
* 用户领取优惠券接口
* */
@RestController
@RequestMapping("/voucher-order")
public class VoucherOrderController {

    @Autowired
    private IVoucherOrderService voucherOrderService;

    @Autowired
    private VoucherReturnService voucherReturns;

    @PostMapping("{orderId}/return")
    public Result returnVoucher(@PathVariable("orderId") Long orderId) {
        return voucherReturns.returnVoucher(orderId);
    }

    @PostMapping("normal/{id}")
    public Result orderNormalVoucher(@PathVariable("id") Long voucherId) {
        return voucherOrderService.orderNormalVoucher(voucherId);
    }

    /**
    * 秒杀券的抢领
    * */
    @PostMapping("seckill/{id}")
    public Result seckillVoucher(@PathVariable("id") Long voucherId) {
        return voucherOrderService.seckillVoucher(voucherId);
    }

    @GetMapping("seckill/{orderId}")
    public Result seckillResult(@PathVariable("orderId") Long orderId, HttpServletResponse response) {
        response.setHeader("Cache-Control", "private, no-store");
        return voucherOrderService.seckillResult(orderId);
    }
}
