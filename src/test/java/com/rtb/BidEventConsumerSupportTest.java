package com.rtb;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.kafka.support.Acknowledgment;
import org.springframework.transaction.support.TransactionSynchronization;
import org.springframework.transaction.support.TransactionSynchronizationManager;

import com.rtb.consumer.BidEventConsumerSupport;
import com.rtb.dto.BidEvent;

import java.util.ArrayList;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;

/**
 * 消费组公共约定单测 —— 不依赖 Spring / Kafka / MySQL，毫秒级跑完。
 *
 * <p>锁住两条「改坏了不会报错、只会静默丢数据」的语义：
 * <ol>
 *   <li><b>ack 只能在事务提交后发生</b>：提前 ack 会在事务回滚时留下「位点已前进、
 *       业务写却没了」的空洞，计费事件永久丢失；</li>
 *   <li><b>兜底 / 无 adId 事件必须跳过</b>：前者污染按广告聚合的统计，
 *       后者在 NOT NULL 列上会触发无限重投（毒丸消息）。</li>
 * </ol>
 */
@DisplayName("消费组公共约定：提交后 ack + 兜底事件过滤")
class BidEventConsumerSupportTest {

    // ---------------- ack 时机 ----------------

    @Test
    @DisplayName("有活动事务时，方法返回时不 ack；提交后才 ack")
    void ackDeferredUntilAfterCommit() {
        Acknowledgment ack = mock(Acknowledgment.class);

        TransactionSynchronizationManager.initSynchronization();
        try {
            BidEventConsumerSupport.ackAfterCommit(ack);
            // 事务尚未提交 —— 绝不能 ack，否则回滚后位点已前进
            verify(ack, never()).acknowledge();

            List<TransactionSynchronization> syncs =
                    new ArrayList<>(TransactionSynchronizationManager.getSynchronizations());
            assertEquals(1, syncs.size(), "应注册且只注册一个同步器");

            syncs.get(0).afterCommit();
            verify(ack).acknowledge();
        } finally {
            TransactionSynchronizationManager.clearSynchronization();
        }
    }

    @Test
    @DisplayName("事务回滚（只走 afterCompletion）时不 ack，消息得以重投")
    void noAckOnRollback() {
        Acknowledgment ack = mock(Acknowledgment.class);

        TransactionSynchronizationManager.initSynchronization();
        try {
            BidEventConsumerSupport.ackAfterCommit(ack);
            List<TransactionSynchronization> syncs =
                    new ArrayList<>(TransactionSynchronizationManager.getSynchronizations());
            // 模拟回滚：Spring 只回调 afterCompletion(STATUS_ROLLED_BACK)，不回调 afterCommit
            syncs.get(0).afterCompletion(TransactionSynchronization.STATUS_ROLLED_BACK);
            verify(ack, never()).acknowledge();
        } finally {
            TransactionSynchronizationManager.clearSynchronization();
        }
    }

    @Test
    @DisplayName("没有活动事务时退化为立即 ack")
    void immediateAckWithoutTransaction() {
        Acknowledgment ack = mock(Acknowledgment.class);
        BidEventConsumerSupport.ackAfterCommit(ack);
        verify(ack).acknowledge();
    }

    // ---------------- 事件过滤 ----------------

    @Test
    @DisplayName("正常竞价事件不应被跳过")
    void normalEventNotSkipped() {
        BidEvent e = BidEvent.builder().eventId("e1").adId(123L).fallback(false).hasAd(true).build();
        assertFalse(BidEventConsumerSupport.shouldSkip(e));
    }

    @Test
    @DisplayName("兜底事件必须跳过（adId 是哨兵值，不是真实投放）")
    void fallbackEventSkipped() {
        BidEvent e = BidEvent.builder().eventId("e1").adId(999999L).fallback(true).hasAd(true).build();
        assertTrue(BidEventConsumerSupport.shouldSkip(e));
    }

    @Test
    @DisplayName("无 adId 的空中标事件必须跳过（否则在 NOT NULL 列上无限重投）")
    void nullAdIdSkipped() {
        BidEvent e = BidEvent.builder().eventId("e1").adId(null).fallback(false).hasAd(false).build();
        assertTrue(BidEventConsumerSupport.shouldSkip(e));
    }
}
