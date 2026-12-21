package com.rtb;

import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.data.redis.core.StringRedisTemplate;

import com.rtb.service.BudgetService;

import java.math.BigDecimal;
import java.time.LocalDate;
import java.time.format.DateTimeFormatter;
import java.util.List;
import java.util.concurrent.TimeUnit;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * 预算 key 的 TTL 与金额舍入集成测试（真连 Redis）。
 *
 * <p>锁住两条「出问题时不会报错、只会悄悄爆内存 / 悄悄少收钱」的语义：
 * <ol>
 *   <li><b>Lua 播种与 initIfAbsent 都必须带 TTL</b>：否则清理任务一旦失败，
 *       旧日期分桶永久堆积，Redis noeviction 写满后扣减全面失败；</li>
 *   <li><b>金额换算统一 HALF_UP</b>：4 位小数的出价按分四舍五入，而不是截断。</li>
 * </ol>
 *
 * <p>使用独立的测试 adId（900020），避免与 BudgetServiceTest 的 900010/900011 互相干扰。
 */
@SpringBootTest
@DisplayName("预算 key：TTL 兜底 + 金额 HALF_UP 舍入")
class BudgetKeyTtlAndRoundingTest {

    private static final long AD_ID = 900020L;
    private static final DateTimeFormatter FMT = DateTimeFormatter.ofPattern("yyyyMMdd");

    @Autowired
    private BudgetService budgetService;

    @Autowired
    private StringRedisTemplate redis;

    private String date;
    private String budgetKey;
    private String spentKey;

    @BeforeEach
    void setUp() {
        date = LocalDate.now().format(FMT);
        budgetKey = "budget:" + AD_ID + ":" + date;
        spentKey = "spent:" + AD_ID + ":" + date;
        redis.delete(List.of(budgetKey, spentKey));
    }

    @AfterEach
    void tearDown() {
        redis.delete(List.of(budgetKey, spentKey));
    }

    @Test
    @DisplayName("Lua 播种的 budget / spent key 都带 TTL（不会永久堆积）")
    void luaSeededKeysHaveTtl() {
        boolean ok = budgetService.deduct(AD_ID, new BigDecimal("100.00"), new BigDecimal("0.10"));
        assertTrue(ok, "预算充足应扣减成功");

        Long budgetTtl = redis.getExpire(budgetKey, TimeUnit.SECONDS);
        Long spentTtl = redis.getExpire(spentKey, TimeUnit.SECONDS);
        assertNotNull(budgetTtl);
        assertNotNull(spentTtl);
        assertTrue(budgetTtl > 0, "budget key 必须带 TTL，实际 ttl=" + budgetTtl);
        assertTrue(spentTtl > 0, "spent key 必须带 TTL，实际 ttl=" + spentTtl);
    }

    @Test
    @DisplayName("initIfAbsent 冷启动播种的 key 也带 TTL")
    void initIfAbsentSetsTtl() {
        // getBalance 在 key 不存在时走 initIfAbsent
        BigDecimal balance = budgetService.getBalance(AD_ID, new BigDecimal("50.00"));
        assertEquals(0, balance.compareTo(new BigDecimal("50.00")));

        Long ttl = redis.getExpire(budgetKey, TimeUnit.SECONDS);
        assertNotNull(ttl);
        assertTrue(ttl > 0, "initIfAbsent 播种的 key 必须带 TTL，实际 ttl=" + ttl);
    }

    @Test
    @DisplayName("金额换算：4 位小数按 HALF_UP 舍入到分（0.5150 -> 52 分）")
    void roundingHalfUpOnFourDecimals() {
        // 0.5150 元 = 51.50 分 → HALF_UP → 52 分（0.52 元）
        boolean ok = budgetService.deduct(AD_ID, new BigDecimal("100.00"), new BigDecimal("0.5150"));
        assertTrue(ok);
        String raw = redis.opsForValue().get(budgetKey);
        assertEquals("9948", raw, "100.00 - 0.52 = 99.48 元 = 9948 分");
    }

    @Test
    @DisplayName("金额换算：0.5123 元按 HALF_UP 得 51 分（不是截断后的 51 分以外的值）")
    void roundingDownBelowHalf() {
        boolean ok = budgetService.deduct(AD_ID, new BigDecimal("100.00"), new BigDecimal("0.5123"));
        assertTrue(ok);
        String raw = redis.opsForValue().get(budgetKey);
        assertEquals("9949", raw, "100.00 - 0.51 = 99.49 元 = 9949 分");
    }

    @Test
    @DisplayName("余额不足时 TTL 不被破坏，key 仍然存在")
    void ttlSurvivesFailedDeduct() {
        boolean ok = budgetService.deduct(AD_ID, new BigDecimal("0.01"), new BigDecimal("5.00"));
        assertFalse(ok, "余额不足应返回 false");

        Long ttl = redis.getExpire(budgetKey, TimeUnit.SECONDS);
        assertNotNull(ttl);
        assertTrue(ttl > 0, "扣减失败后 key 的 TTL 仍应有效");
    }
}
