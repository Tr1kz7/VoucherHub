package com.hmdp.service.impl;

import com.hmdp.entity.VoucherOrder;
import com.hmdp.mapper.VoucherOrderMapper;
import lombok.extern.slf4j.Slf4j;
import org.redisson.api.RLock;
import org.redisson.api.RedissonClient;
import org.springframework.core.io.ClassPathResource;
import org.springframework.data.redis.core.Cursor;
import org.springframework.data.redis.core.ScanOptions;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.data.redis.core.ZSetOperations;
import org.springframework.data.redis.core.script.DefaultRedisScript;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Service;
import org.springframework.transaction.support.TransactionTemplate;

import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Map;
import java.util.UUID;

import static com.hmdp.constant.RedisConstants.*;

/** 校准只暂停对应券的新预扣。已预扣的订单继续由 MQ 和超时扫描器确认。 */
@Service
@Slf4j
public class VoucherStockReconciliationService {
    private static final DefaultRedisScript<Long> REPAIR = new DefaultRedisScript<>();
    private static final String RECONCILING = "RECONCILING";
    private static final int BATCH = 32;
    private static final int OWNER_BATCH = 256;

    static {
        REPAIR.setLocation(new ClassPathResource("reconcile_seckill.lua"));
        REPAIR.setResultType(Long.class);
    }

    private final StringRedisTemplate redis;
    private final JdbcTemplate db;
    private final TransactionTemplate transactions;
    private final VoucherOrderServiceImpl orders;
    private final VoucherOrderMapper mapper;
    private final RedissonClient locks;

    public VoucherStockReconciliationService(StringRedisTemplate redis, JdbcTemplate db,
            TransactionTemplate transactions, VoucherOrderServiceImpl orders,
            VoucherOrderMapper mapper, RedissonClient locks) {
        this.redis = redis;
        this.db = db;
        this.transactions = transactions;
        this.orders = orders;
        this.mapper = mapper;
        this.locks = locks;
    }

    /** 周期核对也能发现 Redis 库存偏低或丢失。初筛结果不直接写回库存。 */
    @Scheduled(initialDelay = 30000, fixedDelay = 60000)
    public void audit() {
        List<long[]> rows = db.query("SELECT s.voucher_id,s.stock FROM tb_seckill_voucher s "
                        + "JOIN tb_voucher v ON v.id=s.voucher_id WHERE v.type=1 AND v.status=1 "
                        + "AND s.begin_time<=NOW() AND s.end_time>NOW() "
                        + "AND (v.valid_until IS NULL OR v.valid_until>NOW())",
                (rs, i) -> new long[]{rs.getLong(1), rs.getLong(2)});
        for (long[] row : rows) {
            String id = Long.toString(row[0]);
            if (!Long.toString(row[1]).equals(redis.opsForValue().get(SECKILL_STOCK_KEY + id))
                    && !hasInFlight(id)) {
                redis.opsForHash().putIfAbsent(SECKILL_RECOVERY, id, RECONCILING);
            }
        }
    }

    /** 兼容升级前已存在的全局 ZSet。冻结后只可能减少，无须把凭证数量当成未落库数量。 */
    private boolean hasInFlight(String id) {
        ScanOptions options = ScanOptions.scanOptions().match("*:*:" + id).count(256).build();
        try (Cursor<ZSetOperations.TypedTuple<String>> cursor =
                     redis.opsForZSet().scan(SECKILL_RESERVED_ORDERS_KEY, options)) {
            return cursor.hasNext();
        }
    }

    @Scheduled(fixedDelay = 500)
    public void recover() {
        Map<Object, Object> states = redis.opsForHash().entries(SECKILL_RECOVERY);
        for (Object key : states.keySet()) {
            try {
                recoverVoucher(Long.parseLong(key.toString()));
            } catch (RuntimeException ex) {
                log.error("秒杀库存校准或排队处理失败，保留状态等待重试，voucherId={}", key, ex);
            }
        }
    }

    void recoverVoucher(long voucherId) {
        String id = Long.toString(voucherId);
        RLock lock = locks.getLock("lock:seckill:recovery:" + id);
        if (!lock.tryLock()) return;
        try {
            if (RECONCILING.equals(redis.opsForHash().get(SECKILL_RECOVERY, id))) {
                if (hasInFlight(id)) return;
                transactions.executeWithoutResult(tx -> reconcile(voucherId));
            }
            // 每轮限制处理数量。Lua 确认队首并原子出队，进程崩溃不会丢掉尚未处理的队首。
            for (int i = 0; i < BATCH; i++) {
                VoucherOrder order = orders.waitingHead(voucherId);
                if (order == null) break;
                if (!mapper.isSeckillOpen(voucherId)) {
                    orders.admission(order, "CLOSE");
                    continue;
                }
                String decision = orders.admission(order, "DRAIN_CHECK");
                if ("RETRY".equals(decision)) break;
                if (!"PASS".equals(decision)) continue;
                VoucherOrderServiceImpl.Attempt attempt = new VoucherOrderServiceImpl.Attempt(order, true);
                orders.sendVoucherOrderInTransaction(attempt);
                if (attempt.result == null || "RETRY".equals(attempt.result)) break;
            }
        } finally {
            lock.unlock();
        }
    }

    private void reconcile(long voucherId) {
        // 与退券保持同样的加锁顺序。待同步退券已增加数据库库存，重建后不能再加一次。
        db.queryForList("SELECT id FROM tb_voucher WHERE id=? FOR UPDATE", Long.class, voucherId);
        List<Integer> stock = db.queryForList("SELECT stock FROM tb_seckill_voucher WHERE voucher_id=? FOR UPDATE",
                Integer.class, voucherId);
        if (stock.isEmpty()) log.error("秒杀库存行不存在，停止售卖，voucherId={}", voucherId);
        List<Long> pending = db.queryForList("SELECT id FROM tb_voucher_order "
                + "WHERE voucher_id=? AND return_pending=1 AND status=3 FOR UPDATE", Long.class, voucherId);
        // 领取标记分批写入带过期时间的临时键，最后一次性切换。中途退出不会展示半份数据。
        String staging = "seckill:staging:" + voucherId + ":" + UUID.randomUUID();
        List<String> batch = new ArrayList<>();
        int count = db.query("SELECT user_id,id FROM tb_voucher_order WHERE voucher_id=? AND claim_slot=1",
                rs -> {
                    int total = 0;
                    while (rs.next()) {
                        batch.add(rs.getString(1));
                        batch.add(rs.getString(2));
                        total++;
                        if (batch.size() == OWNER_BATCH * 2) stage(staging, batch);
                    }
                    if (!batch.isEmpty()) stage(staging, batch);
                    return total;
                }, voucherId);
        String available = stock.isEmpty() ? "0" : Integer.toString(Math.max(0, stock.get(0)));
        Long applied = redis.execute(REPAIR, Collections.singletonList(staging),
                "APPLY", Long.toString(voucherId), available, Integer.toString(count));
        if (!Long.valueOf(1).equals(applied)) throw new IllegalStateException("库存校准状态或临时数据已变化");
        if (!pending.isEmpty()) {
            db.update("UPDATE tb_voucher_order SET return_pending=0 WHERE voucher_id=? AND return_pending=1 AND status=3",
                    voucherId);
        }
        log.info("秒杀库存已校准，voucherId={}，stock={}，pendingReturns={}", voucherId, available, pending.size());
    }

    private void stage(String staging, List<String> batch) {
        batch.add(0, "STAGE");
        Long result = redis.execute(REPAIR, Collections.singletonList(staging), batch.toArray());
        if (!Long.valueOf(1).equals(result)) throw new IllegalStateException("写入临时领取标记失败");
        batch.clear();
    }
}
