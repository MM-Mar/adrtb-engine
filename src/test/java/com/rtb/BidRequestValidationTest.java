package com.rtb;

import jakarta.validation.ConstraintViolation;
import jakarta.validation.Validation;
import jakarta.validation.Validator;
import jakarta.validation.ValidatorFactory;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import com.rtb.dto.BidRequest;

import java.util.Set;
import java.util.stream.Collectors;

import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * 竞价请求入参校验单测 —— 不依赖 Spring / MySQL / Redis / Kafka，毫秒级跑完。
 *
 * <p>锁住两条与「竞价明细能否落库」直接相关的约束：
 * <ol>
 *   <li><b>画像字段可缺省</b>：{@code age / gender} 不传不应被拦（缺省由 {@code BidService}
 *       补 0 后写入 NOT NULL 的 bid_log 列）；</li>
 *   <li><b>字符串长度与列宽对齐</b>：超长字段在入口即被拦，不进入后台批量 INSERT，
 *       避免一条坏数据带走整批明细。</li>
 * </ol>
 */
@DisplayName("BidRequest 入参校验：画像可缺省 + 长度与列宽对齐")
class BidRequestValidationTest {

    private static ValidatorFactory factory;
    private static Validator validator;

    @BeforeAll
    static void init() {
        factory = Validation.buildDefaultValidatorFactory();
        validator = factory.getValidator();
    }

    @AfterAll
    static void close() {
        if (factory != null) {
            factory.close();
        }
    }

    @Test
    @DisplayName("不传 age / gender 属于合法请求")
    void ageAndGenderMayBeAbsent() {
        BidRequest req = new BidRequest();
        req.setSlotCode("slot-01");
        req.setRegion("110000");

        assertTrue(validator.validate(req).isEmpty(),
                "age / gender 可缺省（落库时补 0），不应被校验拦下");
    }

    @Test
    @DisplayName("interests 超过 255 字符（bid_log 列宽）被拦下")
    void overlongInterestsRejected() {
        BidRequest req = new BidRequest();
        req.setSlotCode("slot-01");
        req.setRegion("110000");
        req.setInterests("x".repeat(256));

        Set<String> fields = validator.validate(req).stream()
                .map(ConstraintViolation::getPropertyPath)
                .map(Object::toString)
                .collect(Collectors.toSet());
        assertTrue(fields.contains("interests"), "超长 interests 应被 @Size 拦下");
    }

    @Test
    @DisplayName("slotCode / region 超过列宽被拦下")
    void overlongSlotAndRegionRejected() {
        BidRequest req = new BidRequest();
        req.setSlotCode("s".repeat(33));
        req.setRegion("r".repeat(17));

        Set<String> fields = validator.validate(req).stream()
                .map(ConstraintViolation::getPropertyPath)
                .map(Object::toString)
                .collect(Collectors.toSet());
        assertTrue(fields.contains("slotCode"), "slotCode 超过 32 字符应被拦下");
        assertTrue(fields.contains("region"), "region 超过 16 字符应被拦下");
    }

    @Test
    @DisplayName("合法长度边界不受影响（32 / 16 / 255 恰好放行）")
    void boundaryLengthsAccepted() {
        BidRequest req = new BidRequest();
        req.setSlotCode("s".repeat(32));
        req.setRegion("r".repeat(16));
        req.setInterests("i".repeat(255));

        assertTrue(validator.validate(req).isEmpty(),
                "恰好等于列宽的长度应放行");
    }
}
