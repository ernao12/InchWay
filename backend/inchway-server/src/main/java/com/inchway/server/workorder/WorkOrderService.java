package com.inchway.server.workorder;

import com.inchway.common.api.BizException;
import com.inchway.common.api.ErrorCode;
import com.inchway.common.api.PageResult;
import com.inchway.common.geo.CoordTransformer;
import com.inchway.common.geo.Crs;
import com.inchway.common.geo.LngLat;
import com.inchway.fusion.EventStatus;
import com.inchway.server.media.MediaService;
import com.inchway.server.media.ObjectStorage;
import com.inchway.server.media.StorageProperties;
import com.inchway.server.media.StoredMedia;
import com.inchway.server.obstacle.EventUpdated;
import com.inchway.server.obstacle.FusionService;
import com.inchway.server.obstacle.ReputationRepository;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.OffsetDateTime;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.List;
import java.util.Objects;
import java.util.Optional;
import org.springframework.context.event.EventListener;
import org.springframework.stereotype.Service;
import org.springframework.transaction.support.TransactionTemplate;

/**
 * 工单闭环（FR-W05，规划 §7.1 工单状态机）：事件生效且严重度 ≥ 3 时自动建单，按责任区自动派单（没有匹配时等运营手动派）；
 * 处置单位接单、处置、上传整改照片；运营或审核员验收，通过后向事件追加“工单验收”证据、事件转为已处置，并回写上报人信誉；
 * 事件失效或被驳回时自动取消还没接单的工单。处置单位账号只能看、只能操作本单位的工单。
 */
@Service
public class WorkOrderService {

    static final List<String> DISPATCH_ROLES = List.of("SUPER_ADMIN", "OPERATOR");
    static final List<String> VERIFY_ROLES = List.of("SUPER_ADMIN", "OPERATOR", "REVIEWER");
    static final double HISTORY_RADIUS_M = 30;
    static final Duration HISTORY_WINDOW = Duration.ofDays(180);
    static final int HISTORY_LIMIT = 10;

    /** 发起请求的人。超级管理员可以代处置单位操作（演示方便）。 */
    public record Viewer(long userId, String role, Long orgId) {

        boolean isOneOf(List<String> roles) {
            return roles.contains(role);
        }

        boolean seesAll() {
            return !"ORG_HANDLER".equals(role);
        }

        boolean handles(Long orderOrgId) {
            return "SUPER_ADMIN".equals(role)
                    || ("ORG_HANDLER".equals(role) && orgId != null && orgId.equals(orderOrgId));
        }
    }

    private final WorkOrderRepository orders;
    private final FusionService fusion;
    private final ReputationRepository reputations;
    private final MediaService media;
    private final ObjectStorage storage;
    private final StorageProperties storageProperties;
    private final TransactionTemplate tx;
    private final Clock clock;

    public WorkOrderService(WorkOrderRepository orders, FusionService fusion, ReputationRepository reputations,
                            MediaService media, ObjectStorage storage, StorageProperties storageProperties,
                            TransactionTemplate tx, Clock clock) {
        this.orders = orders;
        this.fusion = fusion;
        this.reputations = reputations;
        this.media = media;
        this.storage = storage;
        this.storageProperties = storageProperties;
        this.tx = tx;
        this.clock = clock;
    }

    /** 事件融合了新证据或状态变化（在融合的事务里同步执行）：生效就保证有工单，失效或驳回就取消还没接单的工单。 */
    @EventListener
    public void onEventUpdated(EventUpdated u) {
        Instant now = clock.instant();
        if (u.to() == EventStatus.ACTIVE && u.severity() >= WorkOrderPolicy.MIN_SEVERITY) {
            createIfAbsent(u, now);
        } else if (u.to() == EventStatus.EXPIRED || u.to() == EventStatus.REJECTED) {
            orders.findOpenByEvent(u.eventId(), now)
                    .filter(o -> WorkOrderAction.CANCEL.allowedFrom(o.status()))
                    .ifPresent(o -> apply(o, WorkOrderAction.CANCEL, null, null,
                            u.to() == EventStatus.EXPIRED ? "事件已失效，自动取消" : "事件被复核驳回，自动取消", null, now));
        }
    }

    private void createIfAbsent(EventUpdated u, Instant now) {
        Duration sla = WorkOrderPolicy.sla(orders.typeSlaHours(u.typeCode()).orElse(null), u.severity());
        Optional<Long> created = orders.insert(u.eventId(), u.severity(), now.plus(sla), now);
        created.ifPresent(id -> {
            orders.log(id, WorkOrderAction.CREATE, null, WorkOrderStatus.TO_DISPATCH, null, null, "事件生效，自动建单",
                    null, now);
            WorkOrderRepository.OrderRow o = orders.find(id, now).orElseThrow();
            orders.orgForPoint(o.lng(), o.lat()).ifPresent(orgId ->
                    apply(o, WorkOrderAction.DISPATCH, null, orgId, "按责任区自动派单", null, now));
        });
    }

    public PageResult<WorkOrderSummary> list(Viewer viewer, WorkOrderStatus status, Long orgId, boolean overdueOnly,
                                             int page, int size) {
        if (page < 1 || size < 1 || size > 100) {
            throw new BizException(ErrorCode.PARAM_INVALID, "page 从 1 开始，size 取 1–100");
        }
        if (!viewer.seesAll() && viewer.orgId() == null) {
            return new PageResult<>(List.of(), 0);
        }
        Long scope = viewer.seesAll() ? orgId : viewer.orgId();
        Instant now = clock.instant();
        List<WorkOrderSummary> rows = orders.page(status, scope, overdueOnly, now, size, (long) (page - 1) * size)
                .stream().map(WorkOrderService::summary).toList();
        return new PageResult<>(rows, orders.count(status, scope, overdueOnly, now));
    }

    public WorkOrderDetail detail(long id, Viewer viewer, Crs crs) {
        Instant now = clock.instant();
        WorkOrderRepository.OrderRow o = load(id, viewer, now);
        LngLat p = CoordTransformer.fromWgs84(new LngLat(o.lng(), o.lat()), crs);
        List<WorkOrderDetail.WorkOrderLogView> logs = orders.logs(id).stream()
                .map(l -> new WorkOrderDetail.WorkOrderLogView(l.id(), l.action(), l.fromStatus(), l.toStatus(),
                        l.operatorName(), l.orgName(), l.comment(),
                        l.photoKey() == null ? null : storage.presignGet(storageProperties.rawBucket(), l.photoKey(),
                                storageProperties.presignTtl()).toString(),
                        l.createdAt()))
                .toList();
        List<WorkOrderDetail.LocationHistory> history = orders.history(o.eventId(), o.lng(), o.lat(),
                        HISTORY_RADIUS_M, now.minus(HISTORY_WINDOW), HISTORY_LIMIT).stream()
                .map(h -> new WorkOrderDetail.LocationHistory(h.eventId(), h.typeCode(), h.typeName(), h.status(),
                        h.firstSeenAt(), h.recurrenceCount(), h.distanceM()))
                .toList();
        return new WorkOrderDetail(summary(o), p.lng(), p.lat(), crs.name(), logs, history, allowedActions(o, viewer));
    }

    public WorkOrderSummary dispatch(long id, long orgId, String comment, Viewer viewer) {
        requireRole(viewer, DISPATCH_ROLES, "只有运营和超级管理员可以派单");
        if (!orders.orgExists(orgId)) {
            throw new BizException(ErrorCode.PARAM_INVALID, "处置单位不存在");
        }
        return act(id, viewer, WorkOrderAction.DISPATCH, orgId, comment, null);
    }

    public WorkOrderSummary returnToDispatch(long id, String comment, Viewer viewer) {
        return act(id, viewer, WorkOrderAction.RETURN, null, comment, null);
    }

    public WorkOrderSummary accept(long id, Viewer viewer) {
        return act(id, viewer, WorkOrderAction.ACCEPT, null, null, null);
    }

    public WorkOrderSummary start(long id, Viewer viewer) {
        return act(id, viewer, WorkOrderAction.START, null, null, null);
    }

    /** 上传整改照片：先校验身份再存照片，避免没有权限的请求也往存储里写文件。 */
    public WorkOrderSummary rectify(long id, byte[] photo, String comment, Viewer viewer) {
        WorkOrderRepository.OrderRow o = load(id, viewer, clock.instant());
        requireHandler(o, viewer);
        StoredMedia stored = media.storeOrderPhoto(photo);
        return act(id, viewer, WorkOrderAction.RECTIFY, null, comment, stored.key());
    }

    /** 验收：通过时向事件追加“工单验收”证据（事件转为已处置），并给事件的上报人记一次“被证实”（§6.2.5）。 */
    public WorkOrderSummary verify(long id, boolean passed, String comment, Viewer viewer) {
        requireRole(viewer, VERIFY_ROLES, "只有运营、审核员和超级管理员可以验收");
        return tx.execute(status -> {
            Instant now = clock.instant();
            WorkOrderRepository.OrderRow o = load(id, viewer, now);
            WorkOrderRepository.OrderRow after = apply(o,
                    passed ? WorkOrderAction.VERIFY_PASS : WorkOrderAction.VERIFY_FAIL, viewer.userId(), null,
                    comment, null, now);
            if (passed) {
                fusion.resolveByOrder(o.eventId());
                for (Long reporter : orders.reporters(o.eventId())) {
                    reputations.recordConfirmed(reporter, now);
                }
            }
            return summary(orders.find(after.id(), now).orElseThrow());
        });
    }

    private WorkOrderSummary act(long id, Viewer viewer, WorkOrderAction action, Long orgId, String comment,
                                 String photoKey) {
        return tx.execute(status -> {
            Instant now = clock.instant();
            WorkOrderRepository.OrderRow o = load(id, viewer, now);
            if (action != WorkOrderAction.DISPATCH) {
                requireHandler(o, viewer);
            }
            return summary(apply(o, action, viewer.userId(), orgId, comment, photoKey, now));
        });
    }

    /** 按状态机执行一个操作并记流转日志；不允许的转换、并发冲突都报 409。 */
    private WorkOrderRepository.OrderRow apply(WorkOrderRepository.OrderRow o, WorkOrderAction action,
                                               Long operatorId, Long orgId, String comment, String photoKey,
                                               Instant now) {
        if (!action.allowedFrom(o.status())) {
            throw new BizException(ErrorCode.IDEMPOTENCY_CONFLICT, "工单当前状态是 " + o.status() + "，不能执行 " + action);
        }
        Long newOrg = switch (action) {
            case DISPATCH -> orgId;
            case RETURN -> null;
            default -> o.orgId();
        };
        OffsetDateTime dispatchedAt = switch (action) {
            case DISPATCH -> OffsetDateTime.ofInstant(now, ZoneOffset.UTC);
            case RETURN -> null;
            default -> o.dispatchedAt();
        };
        WorkOrderStatus to = action.to();
        Instant closedAt = to == WorkOrderStatus.CLOSED || to == WorkOrderStatus.CANCELLED ? now : null;
        if (!orders.transition(o.id(), o.version(), to, newOrg, dispatchedAt, closedAt)) {
            throw new BizException(ErrorCode.IDEMPOTENCY_CONFLICT, "工单刚被别人处理过，请刷新后重试");
        }
        orders.log(o.id(), action, o.status(), to, operatorId, action == WorkOrderAction.DISPATCH ? newOrg : null,
                comment, photoKey, now);
        return orders.find(o.id(), now).orElseThrow();
    }

    private WorkOrderRepository.OrderRow load(long id, Viewer viewer, Instant now) {
        WorkOrderRepository.OrderRow o = orders.find(id, now)
                .orElseThrow(() -> new BizException(ErrorCode.NOT_FOUND, "工单不存在"));
        if (!viewer.seesAll() && !Objects.equals(o.orgId(), viewer.orgId())) {
            throw new BizException(ErrorCode.FORBIDDEN, "只能查看本单位的工单");
        }
        return o;
    }

    private static void requireRole(Viewer viewer, List<String> roles, String message) {
        if (!viewer.isOneOf(roles)) {
            throw new BizException(ErrorCode.FORBIDDEN, message);
        }
    }

    private static void requireHandler(WorkOrderRepository.OrderRow o, Viewer viewer) {
        if (!viewer.handles(o.orgId())) {
            throw new BizException(ErrorCode.FORBIDDEN, "只有工单所属处置单位的账号可以操作");
        }
    }

    private static List<WorkOrderAction> allowedActions(WorkOrderRepository.OrderRow o, Viewer viewer) {
        List<WorkOrderAction> actions = new ArrayList<>();
        switch (o.status()) {
            case TO_DISPATCH -> {
                if (viewer.isOneOf(DISPATCH_ROLES)) {
                    actions.add(WorkOrderAction.DISPATCH);
                }
            }
            case DISPATCHED -> {
                if (viewer.handles(o.orgId())) {
                    actions.add(WorkOrderAction.ACCEPT);
                    actions.add(WorkOrderAction.RETURN);
                }
            }
            case ACCEPTED -> {
                if (viewer.handles(o.orgId())) {
                    actions.add(WorkOrderAction.START);
                }
            }
            case PROCESSING -> {
                if (viewer.handles(o.orgId())) {
                    actions.add(WorkOrderAction.RECTIFY);
                }
            }
            case TO_VERIFY -> {
                if (viewer.isOneOf(VERIFY_ROLES)) {
                    actions.add(WorkOrderAction.VERIFY_PASS);
                    actions.add(WorkOrderAction.VERIFY_FAIL);
                }
            }
            default -> {
            }
        }
        return actions;
    }

    private static WorkOrderSummary summary(WorkOrderRepository.OrderRow o) {
        return new WorkOrderSummary(o.id(), o.eventId(), o.status(), o.severity(), o.typeCode(), o.typeName(),
                o.eventStatus(), o.orgId(), o.orgName(), o.slaDeadline(), o.overdue(), o.recurrenceCount(),
                o.createdAt(), o.dispatchedAt(), o.closedAt());
    }
}
