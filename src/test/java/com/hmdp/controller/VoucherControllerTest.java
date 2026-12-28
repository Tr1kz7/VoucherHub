package com.hmdp.controller;

import com.hmdp.entity.Voucher;
import com.hmdp.service.IVoucherService;
import org.junit.jupiter.api.Test;
import org.springframework.http.HttpStatus;
import org.springframework.test.util.ReflectionTestUtils;

import java.time.LocalDateTime;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.mockito.Mockito.*;

class VoucherControllerTest {
    @Test
    void smtpModeRequiresPublishTokenBeforePublishing() {
        VoucherController controller = new VoucherController();
        IVoucherService vouchers = mock(IVoucherService.class);
        ReflectionTestUtils.setField(controller, "voucherService", vouchers);
        ReflectionTestUtils.setField(controller, "smtpEnabled", true);
        ReflectionTestUtils.setField(controller, "voucherPublishToken", "");
        LocalDateTime start = LocalDateTime.of(2030, 1, 1, 12, 0);
        Voucher voucher = new Voucher().setStock(5).setBeginTime(start).setEndTime(start.plusHours(1));

        assertEquals(HttpStatus.FORBIDDEN, controller.addSeckillVoucher(voucher, null).getStatusCode());
        ReflectionTestUtils.setField(controller, "voucherPublishToken", "publish-token");
        assertEquals(HttpStatus.FORBIDDEN, controller.addSeckillVoucher(voucher, "incorrect").getStatusCode());
        verifyNoInteractions(vouchers);

        assertEquals(HttpStatus.OK, controller.addSeckillVoucher(voucher, "publish-token").getStatusCode());
        ReflectionTestUtils.setField(controller, "smtpEnabled", false);
        assertEquals(HttpStatus.OK, controller.addSeckillVoucher(voucher, null).getStatusCode());
        verify(vouchers, times(2)).addSeckillVoucher(voucher);
    }
}
