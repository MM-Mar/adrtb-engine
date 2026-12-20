package com.rtb.consumer;

import com.fasterxml.jackson.databind.ObjectMapper;
import lombok.extern.slf4j.Slf4j;
import org.apache.kafka.clients.consumer.ConsumerRecord;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.kafka.annotation.KafkaListener;
import org.springframework.kafka.support.Acknowledgment;
import org.springframework.stereotype.Component;
import org.springframework.transaction.annotation.Transactional;

import java.math.BigDecimal;
import com.rtb.dto.BidEvent;

/**
 * 消费组：billing-recon（计费对账）。
 *
 * <p>职责：把每条竞价事件的实扣金额（payPrice）落 {@code billing_event}，
 * 事后与 Redis 预算消耗对账，验证"扣的钱 = 该收的钱"。
 *
 * <p><b>幂等（验收核心：重复投递下对账差异为 0）</b>：
 * 先 {@code INSERT IGNORE processed_event(event_id, 'billing-recon')}，
 * 影响行数=0 说明该事件本组已处理过，直接跳过；再写 {@code billing_event}
 * （唯一键 event_id，重复投递 {@code ON DUPLICATE KEY UPDATE} 不产生重复账单）。
 *
 * <p><b>位点确认时机</b>：事务提交后才 ack（{@link BidEventConsumerSupport#ackAfterCommit}），
 * 避免「位点已提交但业务写回滚」导致计费事件永久丢失。
 * 兜底事件 / 无 adId 事件直接跳过（{@link BidEventConsumerSupport#shouldSkip}）。
 */
@Slf4j
@Component
public class BillingReconConsumer {

    private final JdbcTemplate jdbc;
    private final ObjectMapper objectMapper;

    public BillingReconConsumer(JdbcTemplate jdbc, ObjectMapper objectMapper) {
        this.jdbc = jdbc;
        this.objectMapper = objectMapper;
    }

    @KafkaListener(groupId = "billing-recon", topics = "${rtb.kafka.topic:bid_event}")
    @Transactional
    public void onEvent(ConsumerRecord<String, String> rec, Acknowledgment ack) {
        try {
            BidEvent e = objectMapper.readValue(rec.value(), BidEvent.class);
            // 0) 兜底广告 / 空广告：不是真实计费，跳过（仍需 ack，否则会无限重投）
            if (BidEventConsumerSupport.shouldSkip(e)) {
                log.debug("billing-recon 跳过兜底/空广告事件 eventId={} adId={} fallback={}",
                        e.getEventId(), e.getAdId(), e.isFallback());
                BidEventConsumerSupport.ackAfterCommit(ack);
                return;
            }
            // 1) 幂等去重：本组已处理过则跳过
            int inserted = jdbc.update(
                    "INSERT IGNORE INTO processed_event(event_id, grp) VALUES(?, ?)",
                    e.getEventId(), "billing-recon");
            if (inserted == 0) {
                BidEventConsumerSupport.ackAfterCommit(ack);
                return;
            }
            // 2) 落计费事件（唯一键 event_id 防重复记账）
            jdbc.update(
                    "INSERT INTO billing_event(event_id, ad_id, advertiser_id, pay_price, ts) "
                            + "VALUES(?,?,?,?,?) "
                            + "ON DUPLICATE KEY UPDATE pay_price=VALUES(pay_price)",
                    e.getEventId(),
                    e.getAdId(),
                    e.getAdvertiserId(),
                    e.getPayPrice(),
                    e.getTs());
            // 3) 提交后再 ack
            BidEventConsumerSupport.ackAfterCommit(ack);
        } catch (Exception ex) {
            log.error("billing-recon 处理失败（未 ack，将重投）event={}: {}", rec.value(), ex.getMessage());
            // 重新抛出：触发 @Transactional 回滚，去重标记与业务写同进同退；不 ack → 重投重试
            throw new RuntimeException(ex);
        }
    }
}
