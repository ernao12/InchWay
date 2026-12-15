package com.inchway.server.help;

import com.inchway.common.api.BizException;
import com.inchway.common.api.ErrorCode;
import com.inchway.common.geo.CoordTransformer;
import com.inchway.common.geo.Crs;
import com.inchway.common.geo.LngLat;
import com.inchway.server.help.HelpDtos.CreateRequest;
import com.inchway.server.help.HelpDtos.CreateResult;
import com.inchway.server.help.HelpDtos.HelpView;
import com.inchway.server.help.HelpDtos.LocationRequest;
import com.inchway.server.help.HelpDtos.NearbyHelpView;
import com.inchway.server.help.HelpDtos.PointView;
import com.inchway.server.help.HelpDtos.PresenceView;
import com.inchway.server.help.HelpRepository.HelpRow;
import com.inchway.server.help.HelpTypes.Party;
import com.inchway.server.help.HelpTypes.Status;
import com.inchway.server.privacy.ConsentScope;
import com.inchway.server.privacy.ConsentService;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import org.springframework.dao.DuplicateKeyException;
import org.springframework.data.geo.Point;
import org.springframework.stereotype.Service;

/**
 * 一键呼叫志愿者（FR-H04、FR-H05、FR-S07、FR-U08，规划 §4.5(b)、§7.1 求助状态机）：
 * 发起后向 1 公里内在线、空闲的志愿者推送；60 秒无人接单扩大到 3 公里重新推送；仍无人接单结束广播，提示拨打紧急联系人。
 * 先接单者得（带版本号的条件更新）；接单后双方共享位置，相距 15 米以内自动判定到达；结束或取消时删掉共享位置。
 */
@Service
public class HelpService {

    static final int FIRST_RADIUS_M = 1000;
    static final int WIDER_RADIUS_M = 3000;
    static final Duration BROADCAST_WINDOW = Duration.ofSeconds(60);
    static final double ARRIVE_M = 15;
    /** 接单时允许志愿者比广播半径远这么多（定位误差）。 */
    static final double RADIUS_SLACK_M = 50;
    static final int HEARTBEAT_SECONDS = 10;
    static final String ESCALATED_MESSAGE = "附近暂时没有志愿者接单，请拨打紧急联系人";

    /** 调用接口的人。 */
    public record Caller(long userId, String role) {

        boolean volunteer() {
            return "VOLUNTEER".equals(role);
        }
    }

    private final HelpRepository helps;
    private final HelpRedis redis;
    private final HelpNotifier notifier;
    private final ConsentService consents;
    private final Clock clock;

    public HelpService(HelpRepository helps, HelpRedis redis, HelpNotifier notifier, ConsentService consents,
                       Clock clock) {
        this.helps = helps;
        this.redis = redis;
        this.notifier = notifier;
        this.consents = consents;
        this.clock = clock;
    }

    // ---------------------------------------------------------------- 志愿者在线

    public PresenceView online(Caller c, LocationRequest loc) {
        LngLat w = wgs(loc.lng(), loc.lat(), Crs.parse(loc.crs()));
        requireVolunteer(c);
        consents.require(c.userId(), ConsentScope.HELP);
        redis.online(c.userId(), w.lng(), w.lat());
        return new PresenceView(true, HEARTBEAT_SECONDS);
    }

    public PresenceView offline(Caller c) {
        requireVolunteer(c);
        redis.offline(c.userId());
        return new PresenceView(false, HEARTBEAT_SECONDS);
    }

    public PresenceView presence(Caller c) {
        return new PresenceView(redis.isOnline(c.userId()), HEARTBEAT_SECONDS);
    }

    /** 这位志愿者是否正在服务（已接单或服务中）；停用志愿者前检查。 */
    public boolean isServing(long volunteerId) {
        return helps.findOpenByVolunteer(volunteerId).isPresent();
    }

    /** 强制下线（停用志愿者资格、停用账号时调用）。 */
    public void forceOffline(long userId) {
        redis.offline(userId);
    }

    // ---------------------------------------------------------------- 发起

    /** 发起求助。同一个 Idempotency-Key 重复请求返回同一个求助（移动网络会重试，§4.6）。 */
    public CreateResult create(Caller c, CreateRequest req, String key) {
        if (key == null || key.isBlank() || key.length() > 64) {
            throw new BizException(ErrorCode.PARAM_INVALID, "请求头 Idempotency-Key 必填，最长 64 个字符");
        }
        Crs crs = Crs.parse(req.crs());
        LngLat w = wgs(req.lng(), req.lat(), crs);
        consents.require(c.userId(), ConsentScope.HELP);
        Optional<CreateResult> replay = replay(c, key, crs);
        if (replay.isPresent()) {
            return replay.get();
        }
        helps.findOpenByRequester(c.userId()).ifPresent(h -> {
            throw new BizException(ErrorCode.IDEMPOTENCY_CONFLICT, "你已经有一个进行中的求助（#" + h.id() + "）");
        });
        String note = req.note() == null || req.note().isBlank() ? null : req.note().trim();
        long id;
        try {
            id = helps.insert(c.userId(), req.needType(), note, w.lng(), w.lat(), FIRST_RADIUS_M, key.trim(),
                    clock.instant());
        } catch (DuplicateKeyException e) {
            // 同一个 Key 的并发重试，或者另一个请求刚建了进行中的求助
            return replay(c, key, crs).orElseThrow(
                    () -> new BizException(ErrorCode.IDEMPOTENCY_CONFLICT, "你已经有一个进行中的求助"));
        }
        HelpRow h = load(id);
        return new CreateResult(view(h, c, crs), broadcast(h, FIRST_RADIUS_M));
    }

    private Optional<CreateResult> replay(Caller c, String key, Crs crs) {
        return helps.findByIdempotencyKey(key.trim()).map(h -> {
            if (h.requesterId() != c.userId()) {
                throw new BizException(ErrorCode.IDEMPOTENCY_CONFLICT, "Idempotency-Key 已被使用");
            }
            return new CreateResult(view(h, c, crs), 0);
        });
    }

    /** 推送给半径内在线、空闲的志愿者；返回推送对象的人数（没有推送连接的在轮询附近求助时也能看到）。 */
    private int broadcast(HelpRow h, int radiusM) {
        int n = 0;
        for (HelpRedis.Candidate cand : redis.onlineWithin(h.lng(), h.lat(), radiusM, h.requesterId())) {
            if (helps.findOpenByVolunteer(cand.userId()).isPresent()) {
                continue;
            }
            notifier.send(cand.userId(), "HELP_NEW", crs -> newPayload(h, radiusM, cand.distanceM(), crs));
            n++;
        }
        return n;
    }

    // ---------------------------------------------------------------- 接单与服务

    public HelpView accept(Caller c, long id, Crs crs) {
        requireVolunteer(c);
        consents.require(c.userId(), ConsentScope.HELP);
        HelpRow h = load(id);
        if (h.requesterId() == c.userId()) {
            throw conflict("不能接自己发起的求助");
        }
        if (h.status() != Status.BROADCASTING) {
            throw conflict(h.status().isOpen() ? "已被其他志愿者接单" : "求助已经结束");
        }
        Point p = redis.position(c.userId()).orElseThrow(() -> conflict("请先上线（打开志愿者模式）再接单"));
        double d = distance(p.getX(), p.getY(), h.lng(), h.lat());
        if (d > h.radiusM() + RADIUS_SLACK_M) {
            throw conflict("你不在这个求助的范围内（相距 %.0f 米）".formatted(d));
        }
        helps.findOpenByVolunteer(c.userId()).ifPresent(o -> {
            throw conflict("你还有一个进行中的求助（#" + o.id() + "）");
        });
        boolean ok;
        try {
            ok = helps.accept(id, h.version(), c.userId(), clock.instant());
        } catch (DuplicateKeyException e) {
            throw conflict("你还有一个进行中的求助");
        }
        if (!ok) {
            throw conflict("已被其他志愿者接单");
        }
        redis.putLocation(id, Party.REQUESTER, h.lng(), h.lat());
        redis.putLocation(id, Party.VOLUNTEER, p.getX(), p.getY());
        HelpRow m = load(id);
        notifier.send(m.requesterId(), "HELP_ACCEPTED", cr -> {
            Map<String, Object> payload = base(m);
            payload.put("volunteerName", m.volunteerName());
            payload.put("distanceM", Math.round(d));
            putPoint(payload, p.getX(), p.getY(), cr);
            return payload;
        });
        // 其他收到推送的志愿者：这个求助已被接走
        for (HelpRedis.Candidate cand : redis.onlineWithin(h.lng(), h.lat(), h.radiusM(), h.requesterId())) {
            if (cand.userId() != c.userId()) {
                notifier.send(cand.userId(), "HELP_ACCEPTED", cr -> {
                    Map<String, Object> payload = base(m);
                    payload.put("takenByOther", true);
                    return payload;
                });
            }
        }
        return view(m, c, crs);
    }

    /** 求助进行中双方共享位置；相距 15 米以内自动判定到达。 */
    public HelpView location(Caller c, long id, LocationRequest loc) {
        HelpRow h = load(id);
        Party party = partyOf(h, c);
        if (h.status() != Status.MATCHED && h.status() != Status.IN_SERVICE) {
            throw conflict("求助不在进行中");
        }
        Crs crs = Crs.parse(loc.crs());
        LngLat w = wgs(loc.lng(), loc.lat(), crs);
        redis.putLocation(id, party, w.lng(), w.lat());
        if (party == Party.VOLUNTEER) {
            redis.online(c.userId(), w.lng(), w.lat());
        }
        Party otherParty = party == Party.REQUESTER ? Party.VOLUNTEER : Party.REQUESTER;
        Double d = redis.location(id, otherParty).map(o -> distance(w.lng(), w.lat(), o[0], o[1])).orElse(null);
        long counterpart = party == Party.REQUESTER ? h.volunteerId() : h.requesterId();
        notifier.send(counterpart, "LOC_UPDATE", cr -> {
            Map<String, Object> payload = base(h);
            payload.put("from", party.name());
            putPoint(payload, w.lng(), w.lat(), cr);
            payload.put("distanceM", d == null ? null : Math.round(d));
            return payload;
        });
        HelpRow current = h;
        if (h.status() == Status.MATCHED && d != null && d <= ARRIVE_M
                && helps.arrive(id, h.version(), clock.instant())) {
            current = load(id);
            notifyArrived(current);
        }
        return view(current, c, crs);
    }

    /** 志愿者手动点“已到达”。 */
    public HelpView arrive(Caller c, long id, Crs crs) {
        HelpRow h = load(id);
        if (partyOf(h, c) != Party.VOLUNTEER) {
            throw new BizException(ErrorCode.FORBIDDEN, "只有接单的志愿者能确认到达");
        }
        if (h.status() != Status.MATCHED || !helps.arrive(id, h.version(), clock.instant())) {
            throw conflict("当前状态不能确认到达");
        }
        HelpRow a = load(id);
        notifyArrived(a);
        return view(a, c, crs);
    }

    private void notifyArrived(HelpRow h) {
        for (long user : List.of(h.requesterId(), h.volunteerId())) {
            notifier.send(user, "HELP_ARRIVED", cr -> {
                Map<String, Object> payload = base(h);
                payload.put("volunteerName", h.volunteerName());
                return payload;
            });
        }
    }

    public HelpView finish(Caller c, long id, Crs crs) {
        HelpRow h = load(id);
        Party party = partyOf(h, c);
        if ((h.status() != Status.MATCHED && h.status() != Status.IN_SERVICE)
                || !helps.finish(id, h.version(), clock.instant())) {
            throw conflict("当前状态不能结束服务");
        }
        redis.clearLocations(id);
        long counterpart = party == Party.REQUESTER ? h.volunteerId() : h.requesterId();
        notifier.send(counterpart, "HELP_FINISHED", cr -> {
            Map<String, Object> payload = base(h);
            payload.put("by", party.name());
            return payload;
        });
        return view(load(id), c, crs);
    }

    /** 求助者在广播中或接单后可以取消；志愿者在接单后、到达前可以取消。 */
    public HelpView cancel(Caller c, long id, Crs crs) {
        HelpRow h = load(id);
        Party party = partyOf(h, c);
        boolean allowed = party == Party.REQUESTER
                ? h.status() == Status.BROADCASTING || h.status() == Status.MATCHED
                : h.status() == Status.MATCHED;
        if (!allowed || !helps.cancel(id, h.version(), party, clock.instant())) {
            throw conflict("当前状态不能取消");
        }
        redis.clearLocations(id);
        if (h.status() == Status.BROADCASTING) {
            for (HelpRedis.Candidate cand : redis.onlineWithin(h.lng(), h.lat(), h.radiusM(), h.requesterId())) {
                notifier.send(cand.userId(), "HELP_CANCELLED", cr -> base(h));
            }
        } else {
            long counterpart = party == Party.REQUESTER ? h.volunteerId() : h.requesterId();
            notifier.send(counterpart, "HELP_CANCELLED", cr -> {
                Map<String, Object> payload = base(h);
                payload.put("by", party.name());
                return payload;
            });
        }
        return view(load(id), c, crs);
    }

    // ---------------------------------------------------------------- 定时：扩大范围、结束广播

    /** 广播满 60 秒还没人接：1 公里扩到 3 公里重新推送；3 公里也满 60 秒，结束广播并提示求助者。返回处理的条数。 */
    public int escalateDue(Instant now) {
        int changed = 0;
        for (HelpRow h : helps.dueBroadcasts(now.minus(BROADCAST_WINDOW))) {
            if (h.radiusM() < WIDER_RADIUS_M) {
                if (helps.widen(h.id(), h.version(), WIDER_RADIUS_M, now)) {
                    broadcast(load(h.id()), WIDER_RADIUS_M);
                    changed++;
                }
            } else if (helps.escalate(h.id(), h.version(), now)) {
                notifier.send(h.requesterId(), "HELP_ESCALATED", cr -> {
                    Map<String, Object> payload = base(h);
                    payload.put("message", ESCALATED_MESSAGE);
                    return payload;
                });
                for (HelpRedis.Candidate cand : redis.onlineWithin(h.lng(), h.lat(), h.radiusM(), h.requesterId())) {
                    notifier.send(cand.userId(), "HELP_CANCELLED", cr -> base(h));
                }
                changed++;
            }
        }
        return changed;
    }

    // ---------------------------------------------------------------- 查询

    /** 当前用户进行中的求助（作为求助者或接单志愿者）。 */
    public Optional<HelpView> current(Caller c, Crs crs) {
        return helps.findOpenByRequester(c.userId()).or(() -> helps.findOpenByVolunteer(c.userId()))
                .map(h -> view(h, c, crs));
    }

    public HelpView detail(Caller c, long id, Crs crs) {
        return view(load(id), c, crs);
    }

    /** 志愿者附近正在广播、半径覆盖到自己的求助（推送断线时轮询）。 */
    public List<NearbyHelpView> nearby(Caller c, LocationRequest loc) {
        Crs crs = Crs.parse(loc.crs());
        LngLat w = wgs(loc.lng(), loc.lat(), crs);
        requireVolunteer(c);
        consents.require(c.userId(), ConsentScope.HELP);
        return helps.broadcastingCovering(w.lng(), w.lat(), c.userId()).stream()
                .map(n -> {
                    LngLat p = CoordTransformer.fromWgs84(new LngLat(n.help().lng(), n.help().lat()), crs);
                    return new NearbyHelpView(n.help().id(), n.help().needType(), n.help().needType().label(),
                            n.help().note(), n.distanceM(), p.lng(), p.lat(), n.help().createdAt());
                })
                .toList();
    }

    // ---------------------------------------------------------------- 辅助

    private HelpView view(HelpRow h, Caller c, Crs crs) {
        Party party = partyOf(h, c);
        Optional<double[]> requesterLoc = h.status().isOpen() ? redis.location(h.id(), Party.REQUESTER)
                : Optional.empty();
        double[] requester = requesterLoc.orElse(new double[] {h.lng(), h.lat()});
        Optional<double[]> volunteerLoc = h.status().isOpen() && h.volunteerId() != null
                ? redis.location(h.id(), Party.VOLUNTEER) : Optional.empty();
        double[] counterpart = party == Party.REQUESTER ? volunteerLoc.orElse(null)
                : h.status().isOpen() ? requester : null;
        Double d = volunteerLoc.map(v -> distance(v[0], v[1], requester[0], requester[1])).orElse(null);
        LngLat rp = CoordTransformer.fromWgs84(new LngLat(requester[0], requester[1]), crs);
        PointView cp = null;
        if (counterpart != null) {
            LngLat p = CoordTransformer.fromWgs84(new LngLat(counterpart[0], counterpart[1]), crs);
            cp = new PointView(p.lng(), p.lat());
        }
        return new HelpView(h.id(), h.status(), h.needType(), h.needType().label(), h.note(), party, h.radiusM(),
                h.requesterName(), h.volunteerName(), rp.lng(), rp.lat(), cp, d, crs.name(), h.createdAt(),
                h.matchedAt(), h.arrivedAt(), h.finishedAt());
    }

    private static Party partyOf(HelpRow h, Caller c) {
        if (h.requesterId() == c.userId()) {
            return Party.REQUESTER;
        }
        if (h.volunteerId() != null && h.volunteerId() == c.userId()) {
            return Party.VOLUNTEER;
        }
        throw new BizException(ErrorCode.FORBIDDEN, "只有求助者和接单的志愿者能查看或操作这个求助");
    }

    private HelpRow load(long id) {
        return helps.find(id).orElseThrow(() -> new BizException(ErrorCode.NOT_FOUND, "求助不存在：" + id));
    }

    private static void requireVolunteer(Caller c) {
        if (!c.volunteer()) {
            throw new BizException(ErrorCode.FORBIDDEN, "只有志愿者账号能使用志愿者模式");
        }
    }

    private static BizException conflict(String message) {
        return new BizException(ErrorCode.IDEMPOTENCY_CONFLICT, message);
    }

    private static Map<String, Object> base(HelpRow h) {
        Map<String, Object> m = new LinkedHashMap<>();
        m.put("helpId", h.id());
        return m;
    }

    private static Map<String, Object> newPayload(HelpRow h, int radiusM, double distanceM, Crs crs) {
        Map<String, Object> m = base(h);
        m.put("needType", h.needType().name());
        m.put("needLabel", h.needType().label());
        m.put("note", h.note());
        m.put("distanceM", Math.round(distanceM));
        m.put("radiusM", radiusM);
        putPoint(m, h.lng(), h.lat(), crs);
        return m;
    }

    private static void putPoint(Map<String, Object> m, double lng, double lat, Crs crs) {
        LngLat p = CoordTransformer.fromWgs84(new LngLat(lng, lat), crs);
        m.put("lng", p.lng());
        m.put("lat", p.lat());
        m.put("crs", crs.name());
    }

    private static LngLat wgs(double lng, double lat, Crs crs) {
        return CoordTransformer.toWgs84(new LngLat(lng, lat), crs);
    }

    /** 球面距离（米）。 */
    static double distance(double lng1, double lat1, double lng2, double lat2) {
        double r = 6371008.8;
        double dLat = Math.toRadians(lat2 - lat1);
        double dLng = Math.toRadians(lng2 - lng1);
        double a = Math.sin(dLat / 2) * Math.sin(dLat / 2) + Math.cos(Math.toRadians(lat1))
                * Math.cos(Math.toRadians(lat2)) * Math.sin(dLng / 2) * Math.sin(dLng / 2);
        return 2 * r * Math.asin(Math.min(1, Math.sqrt(a)));
    }
}
