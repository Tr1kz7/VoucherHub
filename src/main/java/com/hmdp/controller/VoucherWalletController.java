package com.hmdp.controller;

import com.hmdp.dto.Result;
import com.hmdp.service.impl.VoucherWalletService;
import lombok.RequiredArgsConstructor;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

import javax.servlet.http.HttpServletResponse;

@RestController
@RequiredArgsConstructor
public class VoucherWalletController {
    private final VoucherWalletService wallet;

    // 兼容旧版“我的优惠券”入口。两个路径都需要登录。
    @GetMapping({"/voucher-wallet", "/voucher-order/mine"})
    public Result list(@RequestParam(defaultValue = "1") int status, HttpServletResponse response) {
        response.setHeader("Cache-Control", "private, no-store");
        return wallet.list(status);
    }
}
