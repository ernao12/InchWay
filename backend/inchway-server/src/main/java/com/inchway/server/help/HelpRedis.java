package com.inchway.server.help;

import com.inchway.server.help.HelpTypes.Party;
import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.Optional;
import org.springframework.data.geo.Distance;
import org.springframework.data.geo.GeoResult;
import org.springframework.data.geo.GeoResults;
import org.springframework.data.geo.Point;
import org.springframework.data.redis.connection.RedisGeoCommands;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.data.redis.domain.geo.GeoReference;
import org.springframework.stereotype.Component;

/**
 * 求助模块放在 Redis 里的两类数据（规划 §4.4、§7.4 志愿者模式）：
 * <ul>
 *   <li>在线志愿者的位置：GEO 集合 + 每人一个 60 秒过期的心跳键（GEO 成员不能单独过期，过期的在查询时顺手清掉）；</li>
 *   <li>求助进行中双方共享的位置：每个求助一个哈希，结束即删（位置不留历史）。</li>
 * </ul>
 * 坐标一律 WGS-84（铁律 1）。
 */
@Component
public class HelpRedis {

    static final String GEO_KEY = "help:volunteers";
    static final String ALIVE_PREFIX = "help:volunteer:alive:";
    static final String LOC_PREFIX = "help:loc:";
    /** 60 秒没有心跳就算下线（志愿者端每 10 秒上报一次）。 */
    static final Duration ALIVE_TTL = Duration.ofSeconds(60);
    /** 共享位置的兜底过期时间：正常情况下求助结束时就删了。 */
    static final Duration LOC_TTL = Duration.ofHours(6);

    record Candidate(long userId, double distanceM) {
    }

    private final StringRedisTemplate redis;

    public HelpRedis(StringRedisTemplate redis) {
        this.redis = redis;
    }

    // ---- 在线志愿者 ----

    void online(long userId, double lng, double lat) {
        redis.opsForGeo().add(GEO_KEY, new Point(lng, lat), String.valueOf(userId));
        redis.opsForValue().set(ALIVE_PREFIX + userId, "1", ALIVE_TTL);
    }

    public void offline(long userId) {
        redis.opsForGeo().remove(GEO_KEY, String.valueOf(userId));
        redis.delete(ALIVE_PREFIX + userId);
    }

    boolean isOnline(long userId) {
        return Boolean.TRUE.equals(redis.hasKey(ALIVE_PREFIX + userId));
    }

    Optional<Point> position(long userId) {
        if (!isOnline(userId)) {
            return Optional.empty();
        }
        List<Point> p = redis.opsForGeo().position(GEO_KEY, String.valueOf(userId));
        return p == null || p.isEmpty() || p.get(0) == null ? Optional.empty() : Optional.of(p.get(0));
    }

    /** 半径内在线的志愿者，按距离由近到远；没心跳的顺手从 GEO 里删掉。 */
    List<Candidate> onlineWithin(double lng, double lat, double radiusM, long excludeUserId) {
        GeoResults<RedisGeoCommands.GeoLocation<String>> results = redis.opsForGeo().search(GEO_KEY,
                GeoReference.fromCoordinate(lng, lat), new Distance(radiusM, RedisGeoCommands.DistanceUnit.METERS),
                RedisGeoCommands.GeoSearchCommandArgs.newGeoSearchArgs().includeDistance().sortAscending());
        List<Candidate> out = new ArrayList<>();
        if (results == null) {
            return out;
        }
        for (GeoResult<RedisGeoCommands.GeoLocation<String>> r : results) {
            long id = Long.parseLong(r.getContent().getName());
            if (id == excludeUserId) {
                continue;
            }
            if (!isOnline(id)) {
                redis.opsForGeo().remove(GEO_KEY, r.getContent().getName());
                continue;
            }
            out.add(new Candidate(id, r.getDistance().getValue()));
        }
        return out;
    }

    // ---- 求助进行中的共享位置 ----

    void putLocation(long helpId, Party party, double lng, double lat) {
        String key = LOC_PREFIX + helpId;
        redis.opsForHash().put(key, party.name(), lng + "," + lat);
        redis.expire(key, LOC_TTL);
    }

    Optional<double[]> location(long helpId, Party party) {
        Object v = redis.opsForHash().get(LOC_PREFIX + helpId, party.name());
        if (v == null) {
            return Optional.empty();
        }
        String[] parts = v.toString().split(",");
        return Optional.of(new double[] {Double.parseDouble(parts[0]), Double.parseDouble(parts[1])});
    }

    void clearLocations(long helpId) {
        redis.delete(LOC_PREFIX + helpId);
    }
}
