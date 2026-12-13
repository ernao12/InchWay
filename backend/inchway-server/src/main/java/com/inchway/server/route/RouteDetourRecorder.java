package com.inchway.server.route;

import java.time.Duration;
import java.time.Instant;
import java.time.OffsetDateTime;
import java.time.ZoneOffset;
import java.util.Collection;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Component;

/**
 * 记下路线绕开了哪些障碍，给“你的上报已帮助 N 次路线绕开障碍”用（FR-U04）。
 * <ul>
 *   <li>只记事件、画像和时刻，不记是谁规划的、从哪到哪（行踪属于敏感个人信息）。</li>
 *   <li>同一用户对同一事件每个整点小时最多记一次：反复规划同一趟行程不重复计。整点按注入的时钟算，
 *       演示时钟加速时随之变化；去重键放在 Redis 里，过两小时自动删除。</li>
 *   <li>上报过这个事件的人自己规划不算，免得自己刷次数。</li>
 *   <li>记录失败只记日志，不影响路线规划。</li>
 * </ul>
 */
@Component
public class RouteDetourRecorder {

    private static final Logger log = LoggerFactory.getLogger(RouteDetourRecorder.class);

    static final String KEY_PREFIX = "iw:detour:";
    static final Duration KEY_TTL = Duration.ofHours(2);

    private final JdbcClient jdbc;
    private final StringRedisTemplate redis;

    public RouteDetourRecorder(JdbcClient jdbc, StringRedisTemplate redis) {
        this.jdbc = jdbc;
        this.redis = redis;
    }

    /** 返回实际记下的条数。 */
    public int record(long userId, Profile profile, Collection<Long> eventIds, Instant now) {
        int recorded = 0;
        for (long eventId : eventIds) {
            try {
                if (reportedBy(eventId, userId)) {
                    continue;
                }
                Boolean first = redis.opsForValue().setIfAbsent(dedupKey(userId, eventId, now), "1", KEY_TTL);
                if (!Boolean.TRUE.equals(first)) {
                    continue;
                }
                jdbc.sql("INSERT INTO route_detour (event_id, profile, created_at) VALUES (:eventId, :profile, :at)")
                        .param("eventId", eventId).param("profile", profile.name())
                        .param("at", OffsetDateTime.ofInstant(now, ZoneOffset.UTC))
                        .update();
                recorded++;
            } catch (RuntimeException e) {
                log.warn("没能记下路线绕开事件 {}：{}", eventId, e.getMessage());
            }
        }
        return recorded;
    }

    /** 去重键：用户、事件、整点小时（按注入的时钟）。 */
    static String dedupKey(long userId, long eventId, Instant now) {
        return KEY_PREFIX + userId + ":" + eventId + ":" + Math.floorDiv(now.getEpochSecond(), 3600);
    }

    private boolean reportedBy(long eventId, long userId) {
        return jdbc.sql("SELECT EXISTS (SELECT 1 FROM obstacle_report WHERE event_id = :eventId AND user_id = :userId)")
                .param("eventId", eventId).param("userId", userId)
                .query(Boolean.class).single();
    }
}
