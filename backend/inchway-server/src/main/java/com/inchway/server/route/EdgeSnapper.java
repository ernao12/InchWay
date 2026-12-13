package com.inchway.server.route;

import com.inchway.server.obstacle.EventUpdated;
import java.util.List;
import java.util.Map;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.boot.context.event.ApplicationReadyEvent;
import org.springframework.context.event.EventListener;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Component;

/**
 * 路网吸附（规划 §6 SQL 4）：新事件挂到最近的边上，路由时按边汇总惩罚。
 * 电梯、过街、坡道类事件优先挂到对应类型的边（50 米内），否则挂到 20 米内最近的边；都没有就不挂（不影响路由）。
 * 例如 D01 电梯检修要挂到电梯边上，才能让轮椅路线改走另一个出入口（§5.6）。
 */
@Component
public class EdgeSnapper {

    private static final Logger log = LoggerFactory.getLogger(EdgeSnapper.class);

    static final double PREFERRED_RADIUS_M = 50;
    static final double ANY_RADIUS_M = 20;
    static final Map<String, List<String>> PREFERRED_EDGE_TYPES = Map.of(
            "D01", List.of("ELEVATOR"),
            "D03", List.of("CROSSING"),
            "B01", List.of("CROSSING", "CURB_RAMP"),
            "B03", List.of("CROSSING", "CURB_RAMP"),
            "B02", List.of("RAMP", "CURB_RAMP"),
            "B04", List.of("RAMP", "CURB_RAMP"));

    private final JdbcClient jdbc;

    public EdgeSnapper(JdbcClient jdbc) {
        this.jdbc = jdbc;
    }

    /** 新建的事件（from 为 null）在融合的同一个事务里吸附。 */
    @EventListener
    public void onEventUpdated(EventUpdated e) {
        if (e.from() == null) {
            snap(e.eventId(), e.typeCode());
        }
    }

    /** 启动时补吸附还没挂上的活事件（路网是后导入的，或导入后新增了边）。 */
    @EventListener(ApplicationReadyEvent.class)
    public void snapUnsnappedLiveEvents() {
        List<Map<String, Object>> rows = jdbc.sql("""
                        SELECT id, type_code FROM obstacle_event
                        WHERE edge_id IS NULL AND status IN ('PENDING', 'ACTIVE')
                          AND EXISTS (SELECT 1 FROM ped_edge)
                        """)
                .query().listOfRows();
        int n = 0;
        for (Map<String, Object> r : rows) {
            if (snap(((Number) r.get("id")).longValue(), (String) r.get("type_code"))) {
                n++;
            }
        }
        if (n > 0) {
            log.info("启动时把 {} 个活事件吸附到了路网上", n);
        }
    }

    /** 返回是否挂上了边。 */
    public boolean snap(long eventId, String typeCode) {
        List<String> preferred = PREFERRED_EDGE_TYPES.get(typeCode);
        if (preferred != null && snapTo(eventId, preferred, PREFERRED_RADIUS_M)) {
            return true;
        }
        return snapTo(eventId, null, ANY_RADIUS_M);
    }

    private boolean snapTo(long eventId, List<String> edgeTypes, double radiusM) {
        String typeFilter = edgeTypes == null ? "" : "AND e.edge_type IN (:types)";
        JdbcClient.StatementSpec spec = jdbc.sql("""
                        UPDATE obstacle_event o
                        SET edge_id = s.id, edge_fraction = s.fraction
                        FROM (
                            SELECT e.id, ST_LineLocatePoint(e.geom, ev.geom) AS fraction
                            FROM obstacle_event ev
                            JOIN ped_edge e ON ST_DWithin(e.geom::geography, ev.geom::geography, :radius)
                            WHERE ev.id = :id %s
                            ORDER BY ST_Distance(e.geom::geography, ev.geom::geography), e.id
                            LIMIT 1
                        ) s
                        WHERE o.id = :id
                        """.formatted(typeFilter))
                .param("id", eventId).param("radius", radiusM);
        if (edgeTypes != null) {
            spec = spec.param("types", edgeTypes);
        }
        return spec.update() > 0;
    }
}
