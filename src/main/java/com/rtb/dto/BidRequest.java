package com.rtb.dto;

import jakarta.validation.constraints.Max;
import jakarta.validation.constraints.Min;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.Size;
import lombok.Data;

import java.util.List;

/**
 * 竞价请求 —— 流量方在用户打开 App 时发来的一次竞价。
 *
 * <p><b>长度约束与 {@code bid_log} 列宽对齐</b>：明细落库是后台批量 INSERT，
 * 一条超长字段会让整批 500 条一起失败。这里用 {@code @Size} 在入口拦掉，
 * 保证进入 {@code BidLog} 的字段都能落库。
 */
@Data
public class BidRequest {

    /** 广告位编码，对应 bid_log.slot_code VARCHAR(32) */
    @NotBlank(message = "不能为空")
    @Size(max = 32, message = "长度不能超过 32")
    private String slotCode;

    /** 地域编码，如 110000，对应 bid_log.region VARCHAR(16) */
    @NotBlank(message = "不能为空")
    @Size(max = 16, message = "长度不能超过 16")
    private String region;

    /**
     * 年龄段，映射到 ad_target.dim_type=2 的取值。
     * 传原始年龄（如 28）由服务端换算成 25-30，避免调用方各写一套映射。
     */
    @Min(value = 0, message = "应在 0~120 之间")
    @Max(value = 120, message = "应在 0~120 之间")
    private Integer age;

    /** 1 男 2 女 0 未知 */
    @Min(value = 0, message = "只能为 0/1/2")
    @Max(value = 2, message = "只能为 0/1/2")
    private Integer gender;

    /** 年龄段，直接传 ad_target 的原值时优先于此字段 */
    @Size(max = 16, message = "长度不能超过 16")
    private String ageBucket;

    /** 兴趣标签，逗号分隔，对应 bid_log.interests VARCHAR(255) */
    @Size(max = 255, message = "长度不能超过 255")
    private String interests;

    /** 广告偏好类目。M1 用它做粗筛，M2 起定向条件走倒排求交 */
    @Size(max = 32, message = "长度不能超过 32")
    private String categoryCode;

    /**
     * 竞价结果详情，演示时展示给用户看。
     * M9 才会被前端真正用起来，M1 先在接口返回里带着，便于冒烟时肉眼核对。
     */
    @Data
    public static class Result {
        private String requestId;
        /** 是否返回了广告 */
        private Boolean hasAd;
        /** 是否为兜底广告（M5 引入）：true=依赖故障/超时/预算耗尽时返回的保底广告，不计费 */
        private Boolean fallback;
        /** 胜出广告 */
        private AdInfo winner;
        /** 候选集大小，检索返回行数 */
        private Integer candidateCnt;
        /** 定向过滤后数量 */
        private Integer matchCnt;
        /** 出价降序后的前 N 条，M1 为 10 */
        private List<AdInfo> topCandidates;
        /** 计费方式：0 一价 1 二价 */
        private Integer priceMode;
        /** 实际成交价（元）。二价下低于胜出者出价，演示时与 winner.bid 对照 */
        private java.math.BigDecimal payPrice;
        private Cost cost;
    }

    @Data
    public static class AdInfo {
        private Long adId;
        private Integer advertiserId;
        private String title;
        private String categoryCode;
        private java.math.BigDecimal bid;
    }

    /** 耗时分段，M2 优化的核心指标是 candidateCost */
    @Data
    public static class Cost {
        private Integer total;
        /** 候选检索耗时 */
        private Integer candidate;
        /** 定向过滤耗时 */
        private Integer filter;
        /** 排序耗时 */
        private Integer sort;
        /** 计费耗时 */
        private Integer bill;
    }
}
