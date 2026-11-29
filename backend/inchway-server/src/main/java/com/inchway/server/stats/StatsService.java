package com.inchway.server.stats;

import com.inchway.common.api.BizException;
import com.inchway.common.api.ErrorCode;
import com.inchway.common.geo.CoordTransformer;
import com.inchway.common.geo.Crs;
import com.inchway.common.geo.LngLat;
import com.inchway.fusion.FusionParams;
import com.inchway.server.web.BboxParam;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.LocalDate;
import java.time.ZoneId;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.Map;
import java.util.function.Function;
import java.util.stream.Collectors;
import org.springframework.stereotype.Service;

/**
 * 统计看板（FR-W06）。各项口径写在对应视图类的注释里，“今天”“每天”一律按北京时间划分。
 * 工单类指标的数据范围和工单列表一致：处置单位账号只统计本单位，其他管理端角色可以按单位筛选。
 */
@Service
public class StatsService {

    static final ZoneId CHINA = ZoneId.of("Asia/Shanghai");
    static final int MAX_DAYS = 366;
    static final Duration RECURRENCE_WINDOW = Duration.ofDays(30);
    static final double MIN_HEX_M = 25;
    static final double MAX_HEX_M = 5000;
    static final int MAX_HEX_CELLS = 5000;
    static final int MAX_LIMIT = 100;

    /** 看统计的人：角色和所属单位决定工单类指标的数据范围。 */
    public record Viewer(String role, Long orgId) {

        StatsRepository.OrderScope scope(Long requestedOrgId) {
            if ("ORG_HANDLER".equals(role)) {
                return new StatsRepository.OrderScope(false, orgId);
            }
            return requestedOrgId == null
                    ? new StatsRepository.OrderScope(true, null)
                    : new StatsRepository.OrderScope(false, requestedOrgId);
        }
    }

    private final StatsRepository stats;
    private final Clock clock;
    private final FusionParams params;

    public StatsService(StatsRepository stats, Clock clock, FusionParams params) {
        this.stats = stats;
        this.clock = clock;
        this.params = params;
    }

    public KpiView kpi(int days, Long orgId, Viewer viewer) {
        checkDays(days);
        Instant now = clock.instant();
        Instant todayStart = LocalDate.ofInstant(now, CHINA).atStartOfDay(CHINA).toInstant();
        Instant from = now.minus(Duration.ofDays(days));
        StatsRepository.OrderScope scope = viewer.scope(orgId);
        StatsRepository.EventCounts e = stats.eventCounts(todayStart, from);
        StatsRepository.OrderCounts o = stats.orderCounts(from, now, scope);
        return new KpiView(days, e.active(), e.pending(), e.reportsToday(), e.aiScreened(), e.aiPassed(),
                ratio(e.aiPassed(), e.aiScreened()), o.closed(), o.onTime(), ratio(o.onTime(), o.closed()),
                o.avgHours(), o.open(), o.overdue(), scope.all() ? null : scope.orgId());
    }

    /** 最近 days 天（含今天）每天的上报数和办结工单数，北京时间。 */
    public List<TrendDay> trend(int days, Long orgId, Viewer viewer) {
        checkDays(days);
        LocalDate today = LocalDate.ofInstant(clock.instant(), CHINA);
        LocalDate first = today.minusDays(days - 1L);
        Instant from = first.atStartOfDay(CHINA).toInstant();
        Map<LocalDate, StatsRepository.DayCount> reports = byDay(stats.reportsByDay(from));
        Map<LocalDate, StatsRepository.DayCount> orders = byDay(stats.closedOrdersByDay(from, viewer.scope(orgId)));
        List<TrendDay> out = new ArrayList<>(days);
        for (LocalDate d = first; !d.isAfter(today); d = d.plusDays(1)) {
            StatsRepository.DayCount r = reports.get(d);
            StatsRepository.DayCount o = orders.get(d);
            out.add(new TrendDay(d, r == null ? 0 : r.n(), o == null ? 0 : o.n(), o == null ? 0 : o.onTime()));
        }
        return out;
    }

    public List<TypeCount> types(int days) {
        checkDays(days);
        return stats.typeCounts(clock.instant().minus(Duration.ofDays(days)));
    }

    /**
     * 蜂窝聚合。sizeM 是地面上的边长；EPSG:3857 在纬度 φ 处把距离放大 1/cos φ 倍，按可视范围中心的纬度换算，
     * 试点范围内的误差可以忽略。
     */
    public HexView hex(BboxParam bboxWgs84, double sizeM, Crs crs) {
        if (!(sizeM >= MIN_HEX_M && sizeM <= MAX_HEX_M)) {
            throw new BizException(ErrorCode.PARAM_INVALID,
                    "格子边长要在 %.0f–%.0f 米之间".formatted(MIN_HEX_M, MAX_HEX_M));
        }
        double centerLat = (bboxWgs84.minLat() + bboxWgs84.maxLat()) / 2;
        double size3857 = sizeM / Math.cos(Math.toRadians(centerLat));
        List<HexCell> cells = stats.hexCells(bboxWgs84.minLng(), bboxWgs84.minLat(), bboxWgs84.maxLng(),
                        bboxWgs84.maxLat(), size3857, clock.instant(),
                        params.halfLifeAfterEnd().toSeconds() / 3600.0, MAX_HEX_CELLS)
                .stream()
                .map(r -> new HexCell(r.i(), r.j(), r.count(), r.weight(), ring(r.xs(), r.ys(), crs)))
                .toList();
        double max = cells.stream().mapToDouble(HexCell::weight).max().orElse(0);
        return new HexView(sizeM, max, cells);
    }

    public List<RecurrentPoint> recurrent(int limit, Crs crs) {
        if (limit < 1 || limit > MAX_LIMIT) {
            throw new BizException(ErrorCode.PARAM_INVALID, "limit 要在 1–" + MAX_LIMIT + " 之间");
        }
        return stats.recurrentPoints(limit).stream()
                .map(r -> {
                    LngLat p = CoordTransformer.fromWgs84(new LngLat(r.lng(), r.lat()), crs);
                    return new RecurrentPoint(r.eventId(), r.typeCode(), r.typeName(), r.status(),
                            r.recurrenceCount(), r.firstSeenAt(), p.lng(), p.lat());
                })
                .toList();
    }

    public List<ComplianceRow> compliance(int days) {
        checkDays(days);
        Instant now = clock.instant();
        Instant from = now.minus(Duration.ofDays(days));
        Instant observedBefore = now.minus(RECURRENCE_WINDOW);
        return Arrays.stream(ComplianceGroup.values())
                .map(g -> {
                    StatsRepository.ComplianceCounts c = stats.compliance(g.typeCodes(), from, observedBefore);
                    return new ComplianceRow(g.name(), g.label(), g.typeCodes(), c.problems(), c.open(),
                            c.rectified(), ratio(c.rectified(), c.problems()), c.observed(), c.recurred(),
                            ratio(c.recurred(), c.observed()));
                })
                .toList();
    }

    private static void checkDays(int days) {
        if (days < 1 || days > MAX_DAYS) {
            throw new BizException(ErrorCode.PARAM_INVALID, "days 要在 1–" + MAX_DAYS + " 之间");
        }
    }

    static Double ratio(long numerator, long denominator) {
        return denominator == 0 ? null : (double) numerator / denominator;
    }

    private static Map<LocalDate, StatsRepository.DayCount> byDay(List<StatsRepository.DayCount> rows) {
        return rows.stream().collect(Collectors.toMap(StatsRepository.DayCount::day, Function.identity()));
    }

    private static double[][] ring(double[] xs, double[] ys, Crs crs) {
        double[][] out = new double[xs.length][];
        for (int k = 0; k < xs.length; k++) {
            LngLat p = CoordTransformer.fromWgs84(new LngLat(xs[k], ys[k]), crs);
            out[k] = new double[] {p.lng(), p.lat()};
        }
        return out;
    }
}
