package com.rtb;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.util.ReflectionTestUtils;

import com.rtb.entity.BidLog;
import com.rtb.service.BidDetailBuffer;

import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.atomic.AtomicInteger;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyList;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/**
 * {@link BidDetailBuffer} 刷盘降级单测 —— 不依赖 Spring / 数据库，毫秒级跑完。
 *
 * <p>锁住一条语义：<b>批量 INSERT 失败时不能整批丢弃</b>。
 * 明细是可丢数据，但「可丢」指的是队列满时可丢弃，不是「一条坏数据带走 499 条好数据」。
 * 批量失败后应降级逐条重试，坏行单独计入 {@code rejected}，其余照常落库。
 *
 * <p>直接调用私有方法 {@code flush} 是为了绕开后台线程与 50/200ms 的攒批窗口，
 * 让断言只针对「失败后的处理路径」这一件事，不引入计时抖动。
 */
@DisplayName("BidDetailBuffer：批量失败降级逐条重试，不整批丢弃")
class BidDetailBufferFlushTest {

    private static List<BidLog> sampleLogs(int n) {
        List<BidLog> list = new ArrayList<>(n);
        for (int i = 0; i < n; i++) {
            BidLog l = new BidLog();
            l.setRequestId("req-" + i);
            l.setSlotCode("slot-01");
            l.setRegion("110000");
            l.setAge(28);
            l.setGender(1);
            l.setInterests("");
            l.setCandidateCnt(1);
            l.setMatchCnt(1);
            l.setHasAd(0);
            l.setCostMs(1);
            l.setCandidateCost(1);
            l.setFilterCost(0);
            l.setSortCost(0);
            l.setBillCost(0);
            l.setBidAt(LocalDateTime.now());
            list.add(l);
        }
        return list;
    }

    /** 批量抛异常 → 逐条重试，全部成功时 flushed=n、rejected=0 */
    @Test
    @DisplayName("批量失败后逐条重试，正常行全部落库")
    void batchFailureFallsBackToPerRowRetry() {
        JdbcTemplate jdbc = mock(JdbcTemplate.class);
        when(jdbc.batchUpdate(anyString(), anyList())).thenThrow(new RuntimeException("batch boom"));
        when(jdbc.update(anyString(), any(Object[].class))).thenReturn(1);

        BidDetailBuffer buffer = new BidDetailBuffer(jdbc);
        List<BidLog> batch = sampleLogs(3);

        ReflectionTestUtils.invokeMethod(buffer, "flush", batch);

        verify(jdbc, org.mockito.Mockito.times(3)).update(anyString(), any(Object[].class));
        assertEquals(3, buffer.flushedTotal(), "逐条重试成功后应计入 3 条");
        assertEquals(0, buffer.rejectedTotal(), "无坏行时 rejected 应为 0");
    }

    /** 批量抛异常 + 其中一条逐条也失败 → 只丢那一条，其余落库 */
    @Test
    @DisplayName("单条坏行只丢自己，同批其余明细照常落库")
    void singleBadRowDoesNotDropWholeBatch() {
        JdbcTemplate jdbc = mock(JdbcTemplate.class);
        when(jdbc.batchUpdate(anyString(), anyList())).thenThrow(new RuntimeException("batch boom"));
        AtomicInteger calls = new AtomicInteger(0);
        when(jdbc.update(anyString(), any(Object[].class))).thenAnswer(inv -> {
            if (calls.incrementAndGet() == 2) {
                throw new RuntimeException("bad row");
            }
            return 1;
        });

        BidDetailBuffer buffer = new BidDetailBuffer(jdbc);
        ReflectionTestUtils.invokeMethod(buffer, "flush", sampleLogs(3));

        assertEquals(3, calls.get(), "三条都应被逐条重试");
        assertEquals(2, buffer.flushedTotal(), "坏行之外的两条应落库");
        assertEquals(1, buffer.rejectedTotal(), "坏行应单独计入 rejected");
    }

    /** 空批次直接返回，不触达数据库 */
    @Test
    @DisplayName("空批次不触达数据库")
    void emptyBatchIsNoop() {
        JdbcTemplate jdbc = mock(JdbcTemplate.class);
        BidDetailBuffer buffer = new BidDetailBuffer(jdbc);

        ReflectionTestUtils.invokeMethod(buffer, "flush", new ArrayList<BidLog>());

        verify(jdbc, org.mockito.Mockito.never()).batchUpdate(anyString(), anyList());
        assertEquals(0, buffer.flushedTotal());
    }
}
