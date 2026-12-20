package com.rtb.consumer;

import org.springframework.kafka.support.Acknowledgment;
import org.springframework.transaction.support.TransactionSynchronization;
import org.springframework.transaction.support.TransactionSynchronizationManager;

import com.rtb.dto.BidEvent;

/**
 * 竞价事件消费的公共约定：<b>提交后再 ack</b> + <b>兜底事件过滤</b>。
 *
 * <p>三个消费组（billing-recon / hourly-preagg / freq-antifraud）结构一致，
 * 这两条语义必须完全一致地实现，否则「至少一次 + 最终只生效一次」会在某一组悄悄失效。
 *
 * <h3>为什么必须「提交后再 ack」</h3>
 * 容器配置的是 {@code ack-mode: manual_immediate}，{@code ack.acknowledge()} 会<b>立刻</b>
 * 把位点提交给 broker。原实现把 ack 写在 {@code @Transactional} 方法体内、业务写之后：
 * 一旦事务最终提交失败（连接中断 / 死锁 / 磁盘满），位点已经提交，这条消息再也不会重投，
 * 计费事件永久丢失——与「计费事件不可丢」直接矛盾。
 *
 * <p>正确顺序是：业务写 → 事务提交 → ack。提交成功才让位点前进；提交失败则不 ack，
 * 消息重投，由 {@code processed_event} 的幂等去重保证「只生效一次」。
 *
 * <p>若调用方没有活动事务（防御性分支），退化为立即 ack。
 */
public final class BidEventConsumerSupport {

    private BidEventConsumerSupport() {
    }

    /**
     * 事务提交后再确认位点；没有活动事务时立即确认。
     *
     * <p>注意：这里只注册 {@code afterCommit}，不注册 {@code afterCompletion}——
     * 回滚时<b>不</b> ack 才是我们要的语义（消息重投 + 幂等去重）。
     */
    public static void ackAfterCommit(Acknowledgment ack) {
        if (TransactionSynchronizationManager.isSynchronizationActive()) {
            TransactionSynchronizationManager.registerSynchronization(new TransactionSynchronization() {
                @Override
                public void afterCommit() {
                    ack.acknowledge();
                }
            });
            return;
        }
        ack.acknowledge();
    }

    /**
     * 是否应跳过该事件（不做任何业务写入，但仍需 ack）。
     *
     * <p>两类事件必须跳过：
     * <ul>
     *   <li>{@code fallback=true} —— 兜底广告是依赖故障时的保底占位，不是真实投放；
     *       它的 adId 是哨兵值（999999），计入 {@code ad_freq} / {@code bid_stat_hourly}
     *       会污染「按广告」的统计，计入 {@code billing_event} 会制造一条永不结算的账单；</li>
     *   <li>{@code adId == null} —— {@code rtb.fallback.enabled=false}（A/B 对照组）时
     *       失败请求返回空广告，adId 为 null。{@code ad_freq.ad_id} / {@code bid_stat_hourly.ad_id}
     *       都是 NOT NULL，写入必然失败并触发无限重投（毒丸消息）。</li>
     * </ul>
     *
     * <p>若将来确实要统计兜底曝光量，应落到<b>单独</b>的计数器，
     * 而不是复用「按 ad_id 聚合」的这两张表。
     */
    public static boolean shouldSkip(BidEvent e) {
        return e.isFallback() || e.getAdId() == null;
    }
}
