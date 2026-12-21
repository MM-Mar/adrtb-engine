package com.rtb.service;

import com.rtb.entity.Ad;
import com.rtb.mapper.AdMapper;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/**
 * 预算耗尽恢复逻辑单测 —— 不依赖 Spring / MySQL / Redis，毫秒级跑完。
 *
 * <p>覆盖两条恢复路径：
 * <ol>
 *   <li><b>每日恢复任务</b>：把 {@code status=3} 批量改回 {@code status=1}；</li>
 *   <li><b>管理端手动重置</b>：同时清 Redis 当日 key 与改 MySQL 状态——只做一半都无法真正恢复。</li>
 * </ol>
 */
@DisplayName("预算耗尽恢复：每日任务 + 手动重置")
class BudgetRecoveryTest {

    private static Ad ad(long id, int status) {
        Ad a = new Ad();
        a.setId(id);
        a.setStatus(status);
        return a;
    }

    // ---------------- 每日恢复任务 ----------------

    @Test
    @DisplayName("每日任务：调用 resetExhaustedToActive 并记录恢复条数")
    void dailyJobResetsExhaustedToActive() {
        AdMapper mapper = mock(AdMapper.class);
        when(mapper.resetExhaustedToActive()).thenReturn(3);
        ExhaustedAdRecoveryJob job = new ExhaustedAdRecoveryJob(mapper);

        job.recoverExhaustedAds();

        verify(mapper).resetExhaustedToActive();
    }

    @Test
    @DisplayName("每日任务：DB 异常被吞掉，不向上抛（不能影响其它调度）")
    void dailyJobSwallowsException() {
        AdMapper mapper = mock(AdMapper.class);
        when(mapper.resetExhaustedToActive()).thenThrow(new RuntimeException("db down"));
        ExhaustedAdRecoveryJob job = new ExhaustedAdRecoveryJob(mapper);

        // 不抛异常即通过
        job.recoverExhaustedAds();
        verify(mapper).resetExhaustedToActive();
    }

    // ---------------- 管理端手动重置 ----------------

    @Test
    @DisplayName("重置：已耗尽广告 → 清 Redis key 且 status 改回 1")
    void resetExhaustedAdClearsRedisAndActivates() {
        AdMapper mapper = mock(AdMapper.class);
        BudgetService budget = mock(BudgetService.class);
        when(mapper.selectById(900001L)).thenReturn(ad(900001L, 3));
        when(budget.resetDailyBudget(900001L)).thenReturn(2L);
        AdAdminService service = new AdAdminService(mapper, budget);

        long deleted = service.resetBudget(900001L);

        assertEquals(2L, deleted);
        verify(budget).resetDailyBudget(900001L);
        verify(mapper).updateStatus(900001L, 1);
    }

    @Test
    @DisplayName("重置：暂停(2)广告只清 Redis，保持暂停（不越权改成在投）")
    void resetPausedAdKeepsPaused() {
        AdMapper mapper = mock(AdMapper.class);
        BudgetService budget = mock(BudgetService.class);
        when(mapper.selectById(900002L)).thenReturn(ad(900002L, 2));
        when(budget.resetDailyBudget(900002L)).thenReturn(1L);
        AdAdminService service = new AdAdminService(mapper, budget);

        service.resetBudget(900002L);

        verify(mapper, never()).updateStatus(any(Long.class), any());
    }

    @Test
    @DisplayName("重置：广告不存在 → 404，不触达 Redis")
    void resetMissingAdNotFound() {
        AdMapper mapper = mock(AdMapper.class);
        BudgetService budget = mock(BudgetService.class);
        when(mapper.selectById(1L)).thenReturn(null);
        AdAdminService service = new AdAdminService(mapper, budget);

        try {
            service.resetBudget(1L);
            throw new AssertionError("应抛 404");
        } catch (com.rtb.common.BizException e) {
            assertEquals(404, e.getStatus());
        }
        verify(budget, never()).resetDailyBudget(any());
    }
}
