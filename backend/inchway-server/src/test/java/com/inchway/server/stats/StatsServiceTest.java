package com.inchway.server.stats;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyDouble;
import static org.mockito.ArgumentMatchers.anyInt;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import com.inchway.common.api.BizException;
import com.inchway.common.geo.Crs;
import com.inchway.fusion.FusionParams;
import com.inchway.server.web.BboxParam;
import java.time.Clock;
import java.time.Instant;
import java.time.LocalDate;
import java.time.ZoneOffset;
import java.util.List;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;

class StatsServiceTest {

    /** 北京时间 2026-11-29 00:30：UTC 还是 28 日，用来检验“今天”按北京时间划分。 */
    private static final Instant NOW = Instant.parse("2026-11-28T16:30:00Z");

    private final StatsRepository repo = mock(StatsRepository.class);
    private final StatsService service =
            new StatsService(repo, Clock.fixed(NOW, ZoneOffset.UTC), FusionParams.defaults());

    @Test
    @DisplayName("处置单位账号固定只看本单位；其他角色不传 orgId 看全部，传了就按单位筛选")
    void orderScope() {
        assertEquals(new StatsRepository.OrderScope(false, 7L), new StatsService.Viewer("ORG_HANDLER", 7L).scope(99L));
        assertEquals(new StatsRepository.OrderScope(false, 7L), new StatsService.Viewer("ORG_HANDLER", 7L).scope(null));
        assertEquals(new StatsRepository.OrderScope(true, null), new StatsService.Viewer("OPERATOR", null).scope(null));
        assertEquals(new StatsRepository.OrderScope(false, 5L), new StatsService.Viewer("REVIEWER", null).scope(5L));
    }

    @Test
    @DisplayName("KPI：今天从北京时间零点算起，窗口从现在往前推；分母为 0 的比例是 null")
    void kpiWindows() {
        when(repo.eventCounts(any(), any())).thenReturn(new StatsRepository.EventCounts(3, 2, 5, 4, 3));
        when(repo.orderCounts(any(), any(), any())).thenReturn(new StatsRepository.OrderCounts(0, 0, null, 6, 1));

        KpiView k = service.kpi(30, null, new StatsService.Viewer("OPERATOR", null));

        verify(repo).eventCounts(Instant.parse("2026-11-28T16:00:00Z"), Instant.parse("2026-10-29T16:30:00Z"));
        assertEquals(0.75, k.aiPassRate(), 1e-12);
        assertNull(k.onTimeRate(), "没有办结的工单时及时率为 null，不是 0");
        assertNull(k.avgHandlingHours());
        assertNull(k.orgId());
        assertEquals(6, k.ordersOpen());
        assertEquals(1, k.ordersOverdue());
    }

    @Test
    @DisplayName("趋势：按北京时间的日期补齐没有数据的日子，含今天")
    void trendFillsMissingDays() {
        LocalDate today = LocalDate.of(2026, 11, 29);
        when(repo.reportsByDay(any())).thenReturn(List.of(
                new StatsRepository.DayCount(today, 4, 0),
                new StatsRepository.DayCount(today.minusDays(2), 1, 0)));
        when(repo.closedOrdersByDay(any(), any())).thenReturn(List.of(
                new StatsRepository.DayCount(today.minusDays(1), 3, 2)));

        List<TrendDay> t = service.trend(3, null, new StatsService.Viewer("OPERATOR", null));

        verify(repo).reportsByDay(Instant.parse("2026-11-26T16:00:00Z"));
        assertEquals(List.of(
                new TrendDay(today.minusDays(2), 1, 0, 0),
                new TrendDay(today.minusDays(1), 0, 3, 2),
                new TrendDay(today, 4, 0, 0)), t);
    }

    @Test
    @DisplayName("蜂窝：地面边长按可视范围中心纬度换算成 EPSG:3857 的边长（纬度 60° 时放大一倍）")
    void hexSizeScaledByLatitude() {
        when(repo.hexCells(anyDouble(), anyDouble(), anyDouble(), anyDouble(), anyDouble(), any(), anyDouble(),
                anyInt())).thenReturn(List.of(new StatsRepository.HexRow(1, 2, 3, 4.5,
                new double[] {10, 11, 12, 10}, new double[] {59.9, 60, 60.1, 59.9})));

        HexView v = service.hex(new BboxParam(10, 59.5, 11, 60.5), 200, Crs.WGS84);

        ArgumentCaptor<Double> size = ArgumentCaptor.forClass(Double.class);
        verify(repo).hexCells(eq(10.0), eq(59.5), eq(11.0), eq(60.5), size.capture(), eq(NOW), anyDouble(),
                eq(StatsService.MAX_HEX_CELLS));
        assertEquals(400, size.getValue(), 1e-9);
        assertEquals(4.5, v.maxWeight());
        assertEquals(4, v.cells().get(0).ring().length);
        assertEquals(11, v.cells().get(0).ring()[1][0]);
        assertEquals(60, v.cells().get(0).ring()[1][1]);
    }

    @Test
    @DisplayName("参数越界返回参数错误")
    void rejectsBadParams() {
        StatsService.Viewer op = new StatsService.Viewer("OPERATOR", null);
        assertThrows(BizException.class, () -> service.kpi(0, null, op));
        assertThrows(BizException.class, () -> service.trend(StatsService.MAX_DAYS + 1, null, op));
        assertThrows(BizException.class, () -> service.types(-1));
        assertThrows(BizException.class, () -> service.hex(new BboxParam(0, 0, 1, 1), 10, Crs.WGS84));
        assertThrows(BizException.class, () -> service.hex(new BboxParam(0, 0, 1, 1), Double.NaN, Crs.WGS84));
        assertThrows(BizException.class, () -> service.recurrent(0, Crs.WGS84));
        assertThrows(BizException.class, () -> service.recurrent(StatsService.MAX_LIMIT + 1, Crs.WGS84));
    }
}
