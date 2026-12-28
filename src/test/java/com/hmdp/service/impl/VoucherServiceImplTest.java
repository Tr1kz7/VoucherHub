package com.hmdp.service.impl;

import com.hmdp.dto.UserDTO;
import com.hmdp.entity.Voucher;
import com.hmdp.mapper.VoucherMapper;
import com.hmdp.utils.UserHolder;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.springframework.test.util.ReflectionTestUtils;

import java.util.Collections;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

class VoucherServiceImplTest {
    @AfterEach
    void clearUser() {
        UserHolder.removeUser();
    }

    @Test
    void shopListUsesTheCurrentViewerOnEveryRequest() {
        VoucherMapper mapper = mock(VoucherMapper.class);
        VoucherServiceImpl service = new VoucherServiceImpl();
        ReflectionTestUtils.setField(service, "baseMapper", mapper);
        List<Voucher> claimed = Collections.singletonList(new Voucher().setId(1L)
                .setType(0).setOrderStatus(1));
        List<Voucher> available = Collections.singletonList(new Voucher().setId(1L).setType(0));
        when(mapper.queryVoucherOfShop(7L, 42L)).thenReturn(claimed);
        when(mapper.queryVoucherOfShop(7L, 43L)).thenReturn(available);
        when(mapper.queryVoucherOfShop(7L, null)).thenReturn(available);

        UserDTO user = new UserDTO();
        user.setId(42L);
        UserHolder.saveUser(user);
        assertEquals(claimed, service.queryVoucherOfShop(7L).getData());
        user.setId(43L);
        assertEquals(available, service.queryVoucherOfShop(7L).getData());
        UserHolder.removeUser();
        assertEquals(available, service.queryVoucherOfShop(7L).getData());
    }
}
