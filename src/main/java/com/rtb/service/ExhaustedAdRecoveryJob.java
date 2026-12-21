package com.rtb.service;

import com.rtb.mapper.AdMapper;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;

/**
 * 预算耗尽广告的每日恢复任务。
 *
 * <p><b>为什么需要它</b>：预算扣减失败时，{@code ExhaustedBuffer} 会把广告回写为
 * {@code ad.status=3}（已耗尽），检索 SQL 的 {@code WHERE a.status = 1} 随即把它排除。
 * 但 Redis 的预算 key 是<b>按天分桶</b>的（{@code budget:{adId}:{yyyyMMdd}}），
 * 跨天之后新日期的 key 不存在，下一次检索会按 {@code ad.daily_budget} 重新播种——
 * 也就是说<b>预算本身已经恢复，而 MySQL 里的 {@code status=3} 却不会自动变回来</b>，
 * 广告会永久「死亡」，除非有人手工改状态。
 *
 * <p>本任务每天在跨天后的第一时刻把所有 {@code status=3} 改回 {@code status=1}。
 * 默认 cron 为 00:05（留 5 分钟给跨天边界，避免在 23:59:59 执行的请求刚标记完就被重置）。
 *
 * <p><b>与手工重置的分工</b>：本任务处理「自然跨天」的恢复，只改 MySQL 状态，不动 Redis
 * （新日期分桶本来就是空的）；{@code POST /admin/ad/{id}/budget/reset} 处理「当天想立刻
 * 恢复」的场景，需要同时删掉当天 Redis 的 budget/spent key。
 */
@Slf4j
@Component
public class ExhaustedAdRecoveryJob {

    private final AdMapper adMapper;

    /** 恢复触发时间（cron：秒 分 时 日 月 周），默认每天 00:05 */
    @Value("${rtb.budget.recovery.cron:0 5 0 * * ?}")
    private String cron;

    public ExhaustedAdRecoveryJob(AdMapper adMapper) {
        this.adMapper = adMapper;
    }

    /**
     * 把所有「已耗尽」广告恢复为「在投」。幂等：重复执行没有副作用（第二次更新 0 行）。
     */
    @Scheduled(cron = "${rtb.budget.recovery.cron:0 5 0 * * ?}")
    public void recoverExhaustedAds() {
        try {
            int rows = adMapper.resetExhaustedToActive();
            log.info("预算耗尽广告每日恢复完成：status 3 -> 1 共 {} 条（cron={}）", rows, cron);
        } catch (Exception e) {
            // 恢复失败不能影响其它调度；明天会重试，期间广告保持 status=3（只是不投放，不会出错）
            log.error("预算耗尽广告每日恢复失败（将在下次调度重试）: {}", e.getMessage());
        }
    }
}
