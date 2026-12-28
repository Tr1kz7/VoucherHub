package com.hmdp.mapper;

import com.hmdp.entity.VoucherOrder;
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
public interface VoucherOrderMapper extends BaseMapper<VoucherOrder> {

    @Select("SELECT EXISTS(SELECT 1 FROM tb_voucher v JOIN tb_seckill_voucher s ON s.voucher_id = v.id "
            + "WHERE v.id = #{id} AND v.type = 1 AND v.status = 1 "
            + "AND (v.valid_until IS NULL OR v.valid_until > NOW()) AND s.begin_time <= NOW() AND s.end_time > NOW())")
    boolean isSeckillOpen(@Param("id") Long id);
}
