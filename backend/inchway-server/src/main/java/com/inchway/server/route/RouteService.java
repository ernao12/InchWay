package com.inchway.server.route;

import com.inchway.common.api.BizException;
import com.inchway.common.api.ErrorCode;
import com.inchway.common.geo.CoordTransformer;
import com.inchway.common.geo.Crs;
import com.inchway.common.geo.LngLat;
import com.inchway.fusion.FusionParams;
import com.inchway.server.privacy.ConsentScope;
import com.inchway.server.privacy.ConsentService;
import com.inchway.server.route.RouteDtos.EntranceOption;
import com.inchway.server.route.RouteDtos.PilotZoneView;
import com.inchway.server.route.RouteDtos.PlanRequest;
import com.inchway.server.route.RouteDtos.PointParam;
import com.inchway.server.route.RouteDtos.RouteEvent;
import com.inchway.server.route.RouteDtos.RoutePlan;
import com.inchway.server.route.RouteDtos.RouteSegment;
import com.inchway.server.route.RouteDtos.RouteView;
import com.inchway.server.route.RouteDtos.StationChoice;
import com.inchway.server.route.RouteDtos.StationView;
import java.time.Clock;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.stream.Collectors;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Service;

/**
 * 画像化路线规划（FR-U07、FR-S06，规划 §5.6、§6.3）。起终点吸附到最近的地面节点；终点是地铁站时以站厅为终点，
 * 路线自然会选对当前画像代价最小、走得通的出入口，再逐个出入口说明原因（如“B 口电梯停用；D 口有直梯”）。
 */
@Service
public class RouteService {

    private static final Logger log = LoggerFactory.getLogger(RouteService.class);

    /** 起终点离路网最近的节点超过这个距离就不规划（多半是不在试点范围里）。 */
    static final double MAX_SNAP_M = 300;

    static final Map<String, String> EDGE_TYPE_LABEL = Map.of(
            "SIDEWALK", "人行道", "CROSSING", "过街", "CURB_RAMP", "缘石坡道", "RAMP", "坡道",
            "STAIRS", "台阶", "ELEVATOR", "电梯", "ESCALATOR", "扶梯", "FOOTWAY", "步行道");

    private final RouteRepository routes;
    private final Clock clock;
    private final FusionParams params;
    private final RouteDetourRecorder detours;
    private final ConsentService consents;

    public RouteService(RouteRepository routes, Clock clock, FusionParams params, RouteDetourRecorder detours,
                        ConsentService consents) {
        this.routes = routes;
        this.clock = clock;
        this.params = params;
        this.detours = detours;
        this.consents = consents;
    }

    /** @param userId 规划的人：只用来给“帮助绕行”去重、排除自己上报的事件，不随记录保存 */
    public RoutePlan plan(PlanRequest req, long userId) {
        Crs crs = Crs.parse(req.crs());
        boolean toStation = req.stationName() != null && !req.stationName().isBlank();
        if (toStation == (req.to() != null)) {
            throw new BizException(ErrorCode.PARAM_INVALID, "终点给一个点（to）或一个地铁站名（stationName），二选一");
        }
        // 先校验坐标合法性（参数错的请求仍返回 400），再检查敏感画像的单独同意
        new LngLat(req.from().lng(), req.from().lat());
        if (req.to() != null) {
            new LngLat(req.to().lng(), req.to().lat());
        }
        Profile profile = req.profile();
        if (isSensitiveProfile(profile)) {
            consents.require(userId, ConsentScope.PROFILE);
        }
        Instant now = clock.instant();
        double hlEnd = params.halfLifeAfterEnd().toSeconds() / 3600.0;
        String edges = RouteRepository.profileEdges(profile, now, hlEnd);
        RouteRepository.NodeHit from = snapNode(req.from(), crs, "起点");
        long start = from.nodeId();

        StationContext station = null;
        Long end;
        if (toStation) {
            String name = req.stationName().trim();
            routes.stationZone(name).ifPresent(z -> requireSameZone(from.zone(), from.zoneName(), z.code(), z.name()));
            station = stationContext(name, edges, start, profile, now, hlEnd);
            end = station.bestHall();
        } else {
            RouteRepository.NodeHit to = snapNode(req.to(), crs, "终点");
            requireSameZone(from.zone(), from.zoneName(), to.zone(), to.zoneName());
            end = to.nodeId();
            if (end == start) {
                throw new BizException(ErrorCode.PARAM_INVALID, "起点和终点太近，吸附到了同一个路口");
            }
        }

        List<RouteRepository.PathRow> profileRows = end == null ? List.of() : routes.path(edges, start, end);
        RouteView route = profileRows.isEmpty() ? null : view(profileRows, profile, now, hlEnd, crs, false);
        if (route != null) {
            try {
                recordDetours(userId, profile, start, end, route, now, hlEnd);
            } catch (RuntimeException e) {
                // 绕行统计只是附带的，算不出来不影响规划
                log.warn("没能统计这次规划绕开的障碍：{}", e.getMessage());
            }
        }

        boolean compare = req.compare() == null || req.compare();
        Long shortestEnd = toStation ? station.nearestHallByLength(start) : end;
        List<RouteRepository.PathRow> shortestRows = compare && shortestEnd != null
                ? routes.path(RouteRepository.SHORTEST_EDGES, start, shortestEnd) : List.of();
        RouteView shortest = shortestRows.isEmpty() ? null : view(shortestRows, profile, now, hlEnd, crs, true);

        // 只有画像路线存在时才谈得上“避开”；走不通时最短路上的障碍留在 shortest.events 里
        List<RouteEvent> avoided = List.of();
        if (shortest != null && route != null) {
            Set<Long> onRoute = route.events().stream().map(RouteEvent::eventId).collect(Collectors.toSet());
            avoided = shortest.events().stream().filter(e -> !onRoute.contains(e.eventId())).toList();
        }

        String reason = null;
        if (route == null) {
            reason = toStation ? station.choice().reason()
                    : unreachableReason(profile, shortestRows, edges, now, hlEnd);
        }
        StationChoice choice = toStation ? station.choiceFor(profileRows) : null;
        return new RoutePlan(profile, crs.name(), route, reason, shortest, avoided, choice);
    }

    public List<StationView> stations(Crs crs) {
        Map<String, List<RouteRepository.StationRow>> byStation = new LinkedHashMap<>();
        for (RouteRepository.StationRow r : routes.allEntrances()) {
            byStation.computeIfAbsent(r.stationName(), k -> new ArrayList<>()).add(r);
        }
        return byStation.entrySet().stream()
                .map(en -> {
                    RouteRepository.StationRow first = en.getValue().get(0);
                    LngLat p = CoordTransformer.fromWgs84(new LngLat(first.lng(), first.lat()), crs);
                    return new StationView(en.getKey(),
                            en.getValue().stream().map(RouteRepository.StationRow::code).toList(), p.lng(), p.lat());
                })
                .toList();
    }

    /** 试点片区（路线只在片区内规划），中心和外包框换到请求的坐标系。 */
    public List<PilotZoneView> zones(Crs crs) {
        return routes.zones().stream().map(z -> {
            LngLat c = CoordTransformer.fromWgs84(new LngLat(z.lng(), z.lat()), crs);
            LngLat sw = CoordTransformer.fromWgs84(new LngLat(z.west(), z.south()), crs);
            LngLat ne = CoordTransformer.fromWgs84(new LngLat(z.east(), z.north()), crs);
            return new PilotZoneView(z.code(), z.name(), c.lng(), c.lat(), sw.lng(), sw.lat(), ne.lng(), ne.lat());
        }).toList();
    }

    // ---- 起终点 ----

    /** 试点路网分成互不相连的片区（规划 v1.28），起终点不在同一个片区时直接说明，不去跑一遍注定失败的最短路。 */
    private static void requireSameZone(String fromZone, String fromName, String toZone, String toName) {
        if (fromZone != null && toZone != null && !fromZone.equals(toZone)) {
            throw new BizException(ErrorCode.PARAM_INVALID,
                    "起点在%s、终点在%s，不在同一个试点片区，两片之间没有步行路网".formatted(fromName, toName));
        }
    }

    private RouteRepository.NodeHit snapNode(PointParam point, Crs crs, String what) {
        LngLat wgs = CoordTransformer.toWgs84(new LngLat(point.lng(), point.lat()), crs);
        RouteRepository.NodeHit hit = routes.nearestNode(wgs.lng(), wgs.lat())
                .orElseThrow(() -> new BizException(ErrorCode.NOT_FOUND, "还没有导入路网，暂时不能规划路线"));
        if (hit.distanceM() > MAX_SNAP_M) {
            throw new BizException(ErrorCode.PARAM_INVALID,
                    "%s离路网太远（%.0f 米），不在试点范围内".formatted(what, hit.distanceM()));
        }
        return hit;
    }

    // ---- 路线视图 ----

    private RouteView view(List<RouteRepository.PathRow> rows, Profile profile, Instant now, double hlEnd, Crs crs,
                           boolean lengthOnly) {
        List<double[]> path = new ArrayList<>();
        List<RouteSegment> segments = new ArrayList<>(rows.size());
        double length = 0;
        double cost = 0;
        for (RouteRepository.PathRow r : rows) {
            for (int k = 0; k < r.xs().length; k++) {
                double[] p = toCrs(r.xs()[k], r.ys()[k], crs);
                if (!path.isEmpty() && k == 0 && same(path.get(path.size() - 1), p)) {
                    continue;
                }
                path.add(p);
            }
            length += r.lengthM();
            cost += r.cost();
            segments.add(new RouteSegment(r.edgeId(), r.edgeType(), r.lengthM(), r.slopePct(),
                    "CROSSING".equals(r.edgeType()) ? r.signal() : null));
        }
        List<Long> edgeIds = rows.stream().map(RouteRepository.PathRow::edgeId).toList();
        List<RouteEvent> events = routes.liveEventsOnEdges(edgeIds, profile, now, hlEnd).stream()
                .filter(e -> affects(e.effect()))
                .map(e -> routeEvent(e, crs))
                .toList();
        return new RouteView(length, lengthOnly ? length : cost, path.toArray(new double[0][]), segments, events);
    }

    /**
     * 帮助绕行（FR-U04）：同一画像不考虑障碍时会走的路线上、实际路线没有经过的活事件，算这次规划因为它们改了道。
     * 和返回给界面的“避开的障碍”（对比普通最短路）不同：最短路上的台阶轮椅本来就不走，台阶上的障碍不算轮椅绕开的。
     * 终点是地铁站时，按实际路线选中的站厅比较。
     */
    private void recordDetours(long userId, Profile profile, long start, long end, RouteView route, Instant now,
                               double hlEnd) {
        List<RouteRepository.PathRow> baseline = routes.path(RouteRepository.profileEdgesIgnoringEvents(profile),
                start, end);
        if (baseline.isEmpty()) {
            return;
        }
        Set<Long> onRoute = route.events().stream().map(RouteEvent::eventId).collect(Collectors.toSet());
        List<Long> baselineEdges = baseline.stream().map(RouteRepository.PathRow::edgeId).toList();
        Set<Long> detoured = routes.liveEventsOnEdges(baselineEdges, profile, now, hlEnd).stream()
                .filter(e -> affects(e.effect()))
                .map(RouteRepository.EventRow::eventId)
                .filter(id -> !onRoute.contains(id))
                .collect(Collectors.toCollection(LinkedHashSet::new));
        if (!detoured.isEmpty()) {
            detours.record(userId, profile, detoured, now);
        }
    }

    /** 分类表里该画像的倍率是“阻断”“按坡度规则”或大于 1 的数，才算对这个画像有影响。 */
    static boolean affects(String effect) {
        if (effect == null) {
            return false;
        }
        if ("BLOCK".equals(effect) || "SLOPE_RULE".equals(effect)) {
            return true;
        }
        try {
            return Double.parseDouble(effect) > 1;
        } catch (NumberFormatException e) {
            return false;
        }
    }

    private static RouteEvent routeEvent(RouteRepository.EventRow e, Crs crs) {
        double[] p = toCrs(e.lng(), e.lat(), crs);
        return new RouteEvent(e.eventId(), e.typeCode(), e.typeName(), e.status(), e.severity(), e.credibility(),
                "ACTIVE".equals(e.status()) && "BLOCK".equals(e.effect()), p[0], p[1]);
    }

    /** 走不通时说明最短路上卡在哪里：对该画像不可通行的路段按原因计数。 */
    private String unreachableReason(Profile profile, List<RouteRepository.PathRow> shortestRows, String edges,
                                     Instant now, double hlEnd) {
        if (shortestRows.isEmpty()) {
            return "起点和终点之间的路网不连通";
        }
        List<Long> ids = shortestRows.stream().map(RouteRepository.PathRow::edgeId).toList();
        Set<Long> blockedByEvent = routes.liveEventsOnEdges(ids, profile, now, hlEnd).stream()
                .filter(e -> "ACTIVE".equals(e.status()) && "BLOCK".equals(e.effect()))
                .map(RouteRepository.EventRow::edgeId)
                .collect(Collectors.toSet());
        Map<String, Integer> counts = new LinkedHashMap<>();
        for (RouteRepository.PathRow r : shortestRows) {
            String why;
            if (blockedByEvent.contains(r.edgeId())) {
                why = "生效的阻断障碍";
            } else if ("STAIRS".equals(r.edgeType())) {
                why = "台阶";
            } else if ("ESCALATOR".equals(r.edgeType())) {
                why = "扶梯";
            } else {
                continue;
            }
            counts.merge(why, 1, Integer::sum);
        }
        String detail = counts.isEmpty() ? "坡度、净宽或路缘高差不满足要求的路段"
                : counts.entrySet().stream().map(e -> e.getKey() + " " + e.getValue() + " 处")
                        .collect(Collectors.joining("、"));
        return "按%s画像走不通：最短路线上有%s，附近没有可以替代的路段".formatted(profile.label(), detail);
    }

    // ---- 地铁站 ----

    private StationContext stationContext(String name, String edges, long start, Profile profile, Instant now,
                                          double hlEnd) {
        List<RouteRepository.EntranceRow> entrances = routes.entrances(name);
        if (entrances.isEmpty()) {
            throw new BizException(ErrorCode.NOT_FOUND, "路网里没有这个地铁站：" + name);
        }
        List<Long> halls = routes.hallNodes(name);
        if (halls.isEmpty()) {
            throw new BizException(ErrorCode.NOT_FOUND, "这个站的出入口还没有连到站厅，路网数据不完整：" + name);
        }
        List<RouteRepository.EndCost> hallCosts = routes.reachableEnds(edges, start, halls);
        Map<Long, Double> street = new HashMap<>();
        for (RouteRepository.EndCost c : routes.reachableEnds(edges, start,
                entrances.stream().map(RouteRepository.EntranceRow::nodeId).toList())) {
            street.put(c.node(), c.cost());
        }
        // 起点就是某个出入口节点时，到它的代价为 0（pgr_dijkstraCost 不返回起点到自身）
        street.putIfAbsent(start, 0.0);
        List<RouteRepository.VerticalRow> verticals = routes.verticalLinks(edges, name);
        List<Long> verticalIds = verticals.stream().map(RouteRepository.VerticalRow::edgeId).toList();
        List<RouteRepository.EventRow> verticalEvents = routes.liveEventsOnEdges(verticalIds, profile, now, hlEnd);
        List<RouteRepository.ClosureRow> closures = routes.closures(verticalIds, profile);
        return new StationContext(name, profile, entrances, halls, hallCosts, street, verticals, verticalEvents,
                closures);
    }

    /** 一次规划里关于终点站的全部数据。 */
    private final class StationContext {
        private final String name;
        private final Profile profile;
        private final List<RouteRepository.EntranceRow> entrances;
        private final List<Long> halls;
        private final List<RouteRepository.EndCost> hallCosts;
        private final Map<Long, Double> streetCost;
        private final List<RouteRepository.VerticalRow> verticals;
        private final List<RouteRepository.EventRow> verticalEvents;
        private final List<RouteRepository.ClosureRow> closures;

        StationContext(String name, Profile profile, List<RouteRepository.EntranceRow> entrances, List<Long> halls,
                       List<RouteRepository.EndCost> hallCosts, Map<Long, Double> streetCost,
                       List<RouteRepository.VerticalRow> verticals, List<RouteRepository.EventRow> verticalEvents,
                       List<RouteRepository.ClosureRow> closures) {
            this.name = name;
            this.profile = profile;
            this.entrances = entrances;
            this.halls = halls;
            this.hallCosts = hallCosts;
            this.streetCost = streetCost;
            this.verticals = verticals;
            this.verticalEvents = verticalEvents;
            this.closures = closures;
        }

        /** 画像代价最小、走得通的站厅；都走不通时为 null。 */
        Long bestHall() {
            return hallCosts.isEmpty() ? null : hallCosts.get(0).node();
        }

        /** 普通最短路的终点：按长度最近的站厅。 */
        Long nearestHallByLength(long start) {
            List<RouteRepository.EndCost> c = routes.reachableEnds(RouteRepository.SHORTEST_EDGES, start, halls);
            return c.isEmpty() ? null : c.get(0).node();
        }

        StationChoice choice() {
            return choiceFor(List.of());
        }

        /** 推荐的出入口取路线实际经过的那个竖向连接；没有路线时只给各口的情况。 */
        StationChoice choiceFor(List<RouteRepository.PathRow> route) {
            Set<Long> routeEdges = route.stream().map(RouteRepository.PathRow::edgeId).collect(Collectors.toSet());
            RouteRepository.VerticalRow used = verticals.stream().filter(v -> routeEdges.contains(v.edgeId()))
                    .findFirst().orElse(null);
            String chosen = used == null ? null : used.code();
            List<EntranceOption> options = new ArrayList<>();
            for (RouteRepository.EntranceRow en : entrances) {
                options.add(option(en));
            }
            options.sort(Comparator.comparing((EntranceOption o) -> !o.reachable())
                    .thenComparing(o -> o.costM() == null ? Double.MAX_VALUE : o.costM())
                    .thenComparing(EntranceOption::code));
            return new StationChoice(name, chosen, reason(chosen, used == null ? null : used.edgeType(), options),
                    options);
        }

        private EntranceOption option(RouteRepository.EntranceRow en) {
            double vertical = verticals.stream()
                    .filter(v -> v.code().equals(en.code()) && v.cost() >= 0)
                    .mapToDouble(RouteRepository.VerticalRow::cost).min().orElse(-1);
            Double street = streetCost.get(en.nodeId());
            boolean reachable = street != null && vertical >= 0;
            Set<Long> ownEdges = verticals.stream().filter(v -> v.code().equals(en.code()))
                    .map(RouteRepository.VerticalRow::edgeId).collect(Collectors.toSet());
            // 人工封闭（如“直梯暂停使用”）：直梯被封闭时用原因代替“有直梯”
            List<RouteRepository.ClosureRow> closed = closures.stream().filter(c -> ownEdges.contains(c.edgeId())).toList();
            boolean elevatorClosed = closed.stream().anyMatch(c -> "ELEVATOR".equals(c.edgeType()));
            List<String> notes = new ArrayList<>();
            if (!elevatorClosed) {
                notes.add(en.hasElevator() ? "有直梯" : "没有直梯");
            }
            closed.forEach(c -> notes.add(c.note()));
            if (en.hasRamp()) {
                notes.add("有坡道");
            }
            switch (en.escalator()) {
                case "UP" -> notes.add("扶梯只上行（进站方向）");
                case "DOWN" -> notes.add("扶梯只下行（进站方向）");
                case "BOTH" -> notes.add("扶梯双向");
                default -> { }
            }
            for (RouteRepository.EventRow e : verticalEvents) {
                if (!ownEdges.contains(e.edgeId()) || !affects(e.effect())) {
                    continue;
                }
                boolean blocking = "ACTIVE".equals(e.status()) && "BLOCK".equals(e.effect());
                notes.add("%s%s（事件 #%d）".formatted(e.typeName(), blocking ? "" : "，待确认", e.eventId()));
            }
            if (!reachable && street == null) {
                notes.add("到这个口的路走不通");
            } else if (!reachable && !closed.isEmpty()) {
                // 封闭原因已经说明了为什么走不通
            } else if (!reachable && profile.wheelchair()) {
                notes.add("进站只有台阶或扶梯，轮椅走不通");
            } else if (!reachable) {
                notes.add("进站走不通");
            }
            return new EntranceOption(en.code(), en.hasElevator(), en.escalator(), en.hasRamp(), reachable,
                    reachable ? street + vertical : null, notes);
        }

        /** chosenType 是路线实际经过的竖向连接（电梯、扶梯、楼梯），按它说明推荐理由。 */
        private String reason(String chosen, String chosenType, List<EntranceOption> options) {
            List<String> others = options.stream()
                    .filter(o -> !o.code().equals(chosen) && !o.reachable())
                    .map(o -> o.code() + " 口" + blockingNote(o))
                    .toList();
            if (chosen == null) {
                return "按%s画像，%s的出入口都走不通：%s".formatted(profile.label(), name,
                        options.stream().map(o -> o.code() + " 口" + blockingNote(o)).collect(Collectors.joining("；")));
            }
            EntranceOption c = options.stream().filter(o -> o.code().equals(chosen)).findFirst().orElseThrow();
            String facility = switch (chosenType == null ? "" : chosenType) {
                case "ELEVATOR" -> "有直梯";
                case "ESCALATOR" -> "有扶梯";
                case "STAIRS" -> "走楼梯进站";
                default -> c.hasElevator() ? "有直梯" : c.hasRamp() ? "有坡道" : "代价最小";
            };
            // 推荐的口本身有封闭的设施（如直梯暂停使用、只能走楼梯）时也说一句
            Set<String> closureNotes = closures.stream().map(RouteRepository.ClosureRow::note).collect(Collectors.toSet());
            String own = c.notes().stream().filter(closureNotes::contains).map(n -> "，" + n).collect(Collectors.joining());
            String tail = others.isEmpty() ? "" : "；" + String.join("；", others);
            return "推荐 %s 口：%s%s%s".formatted(chosen, facility, own, tail);
        }

        /** 一个口走不通的主要原因：优先说事件，其次说人工封闭的原因，再次说缺设施。 */
        private String blockingNote(EntranceOption o) {
            Set<String> closureNotes = closures.stream().map(RouteRepository.ClosureRow::note).collect(Collectors.toSet());
            return o.notes().stream().filter(n -> n.contains("事件 #") && !n.contains("待确认")).findFirst()
                    .or(() -> o.notes().stream().filter(closureNotes::contains).findFirst())
                    .or(() -> o.notes().stream().filter(n -> n.contains("走不通")).findFirst())
                    .orElse("代价更高");
        }
    }

    /** 轮椅、视障、老年属于敏感出行画像，使用前需要单独同意；婴儿车、拉杆箱不需要。 */
    private static boolean isSensitiveProfile(Profile profile) {
        return profile == Profile.WC_M || profile == Profile.WC_E || profile == Profile.VI || profile == Profile.ELD;
    }

    private static double[] toCrs(double lng, double lat, Crs crs) {
        LngLat p = CoordTransformer.fromWgs84(new LngLat(lng, lat), crs);
        return new double[] {p.lng(), p.lat()};
    }

    private static boolean same(double[] a, double[] b) {
        return Math.abs(a[0] - b[0]) < 1e-9 && Math.abs(a[1] - b[1]) < 1e-9;
    }
}
