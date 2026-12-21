package com.rtb.service;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import com.rtb.entity.Ad;

import java.math.BigDecimal;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;

/**
 * 二价成交价语义单测 —— 不依赖 Spring / MySQL / Redis / Kafka，毫秒级跑完。
 *
 * <p>锁定 {@code BidService.secondPrice} 的<b>语义 A</b>：次高价取候选列表中紧邻的下一位，
 * <b>不</b>预探测它是否还有预算。这是刻意的工程取舍（详见 {@code BidService#bid} ③ 段注释），
 * 不是缺陷——但它是「最容易被后来的重构改掉、且改掉之后不会报错、只会悄悄改变计费金额」
 * 的逻辑，所以必须用测试固定下来。
 *
 * <p>如果哪天决定改成语义 B（跳过付不起的候选），这些用例会失败，
 * 提醒改动人同步更新文档、压测口径与简历里的成交价数据。
 */
@DisplayName("二价成交价：次高取紧邻下一位（语义 A）")
class BidServiceSecondPriceTest {

    private static final BigDecimal INC = new BigDecimal("0.01");

    private static Ad ad(long id, String bid) {
        Ad a = new Ad();
        a.setId(id);
        a.setBid(new BigDecimal(bid));
        return a;
    }

    @Test
    @DisplayName("第一名胜出：成交价 = 次高价 + 最小加价")
    void topCandidatePaysSecondPricePlusIncrement() {
        List<Ad> matched = List.of(ad(1, "2.00"), ad(2, "1.50"), ad(3, "0.80"));

        assertEquals(0, BidService.secondPrice(matched, 0, INC).compareTo(new BigDecimal("1.51")));
    }

    @Test
    @DisplayName("成交价不超过自身出价（min 上限）")
    void neverExceedsOwnBid() {
        // 次高价 1.00 + 0.01 = 1.01，但自身只出 1.00 → 取 1.00
        List<Ad> matched = List.of(ad(1, "1.00"), ad(2, "1.00"));

        assertEquals(0, BidService.secondPrice(matched, 0, INC).compareTo(new BigDecimal("1.00")));
    }

    @Test
    @DisplayName("只有一名候选：次高取自身，成交价 = 自身出价")
    void singleCandidatePaysOwnBid() {
        List<Ad> matched = List.of(ad(1, "0.75"));

        assertEquals(0, BidService.secondPrice(matched, 0, INC).compareTo(new BigDecimal("0.75")));
    }

    @Test
    @DisplayName("语义 A：次名已预算耗尽仍计入次高价（本分支刻意保留）")
    void insolventRunnerUpStillSetsPrice() {
        // 第 2 名出价 0.90 但预算为 0（本次必然扣款失败）。
        // 语义 A 下第 1 名成交价仍是 0.90 + 0.01，而不是跳到第 3 名的 0.50 + 0.01。
        List<Ad> matched = List.of(ad(1, "1.00"), ad(2, "0.90"), ad(3, "0.50"));

        assertEquals(0, BidService.secondPrice(matched, 0, INC).compareTo(new BigDecimal("0.91")),
                "若此断言失败，说明二价口径已从语义 A 改为 B，需同步更新文档/压测数据");
    }

    @Test
    @DisplayName("fall-through：次名胜出时，用第三名出价计价")
    void fallThroughToSecondCandidate() {
        // 第 1 名扣款失败跳到第 2 名；此时第 2 名的「次高」是第 3 名
        List<Ad> matched = List.of(ad(1, "1.00"), ad(2, "0.90"), ad(3, "0.50"));

        assertEquals(0, BidService.secondPrice(matched, 1, INC).compareTo(new BigDecimal("0.51")));
    }

    @Test
    @DisplayName("末位候选：次高取自身，成交价 = 自身出价")
    void lastCandidatePaysOwnBid() {
        List<Ad> matched = List.of(ad(1, "1.00"), ad(2, "0.90"));

        assertEquals(0, BidService.secondPrice(matched, 1, INC).compareTo(new BigDecimal("0.90")));
    }

    @Test
    @DisplayName("小数精度：1 分加价在 4 位小数上精确")
    void precisionOnFourDecimals() {
        List<Ad> matched = List.of(ad(1, "0.5123"), ad(2, "0.5000"));

        assertEquals(0, BidService.secondPrice(matched, 0, INC).compareTo(new BigDecimal("0.5100")),
                "0.5000 + 0.01 = 0.5100，应精确等于，不应出现浮点误差");
    }
}
