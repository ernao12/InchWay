package com.inchway.server.privacy;

import com.inchway.common.api.BizException;
import com.inchway.common.api.ErrorCode;
import com.inchway.server.help.HelpRedis;
import com.inchway.server.help.HelpRepository;
import com.inchway.server.privacy.ConsentDtos.ConsentView;
import com.inchway.server.privacy.ConsentRepository.ConsentRow;
import com.inchway.server.system.AuditLog;
import java.time.Clock;
import java.time.Instant;
import java.util.EnumMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

/**
 * 敏感个人信息的单独同意与撤回（SRS SEC-05）。
 *
 * <p>两项同意（HELP、PROFILE）各自独立记录，不与登录或用户协议捆绑；每次同意和撤回都写审计日志。
 * 撤回 HELP 时，进行中的求助拒绝撤回（409 A0507）；否则抹去该用户作为求助者的已结束求助备注、粗化位置并下线志愿者状态。
 */
@Service
public class ConsentService {

    /** 当前同意文本版本号（常量）。 */
    public static final String POLICY_VERSION = "v1";

    private static final List<ConsentScope> ORDERED_SCOPES = List.of(ConsentScope.HELP, ConsentScope.PROFILE);

    private final ConsentRepository consents;
    private final HelpRepository helps;
    private final HelpRedis helpRedis;
    private final AuditLog audit;
    private final Clock clock;

    public ConsentService(ConsentRepository consents, HelpRepository helps, HelpRedis helpRedis,
                          AuditLog audit, Clock clock) {
        this.consents = consents;
        this.helps = helps;
        this.helpRedis = helpRedis;
        this.audit = audit;
        this.clock = clock;
    }

    /** 返回两项单独同意状态，固定顺序为 HELP、PROFILE。 */
    public List<ConsentView> list(long userId) {
        Map<ConsentScope, ConsentRow> byScope = new EnumMap<>(ConsentScope.class);
        for (ConsentRow r : consents.findByUser(userId)) {
            byScope.put(r.scope(), r);
        }
        return ORDERED_SCOPES.stream()
                .map(scope -> toView(scope, byScope.get(scope)))
                .toList();
    }

    /** 授予同意；可重复调用，更新 granted_at、policy_version 并清空 revoked_at。 */
    @Transactional
    public ConsentView grant(long userId, ConsentScope scope, String policyVersion, String ip) {
        if (!POLICY_VERSION.equals(policyVersion)) {
            throw new BizException(ErrorCode.PARAM_INVALID, "同意的文本已更新，请刷新后再看一遍");
        }
        Instant now = clock.instant();
        consents.upsertGrant(userId, scope, policyVersion, now);
        audit.record(userId, "CONSENT_GRANT", "USER", userId, ip, now);
        return toView(scope, consents.find(userId, scope).orElse(null));
    }

    /** 撤回同意；本来就没同意时原样返回。 */
    @Transactional
    public ConsentView revoke(long userId, ConsentScope scope, String ip) {
        if (scope == ConsentScope.HELP && helps.hasOpenHelp(userId)) {
            throw new BizException(ErrorCode.CONSENT_IN_USE);
        }
        Optional<ConsentRow> existing = consents.find(userId, scope);
        if (existing.isEmpty() || existing.get().revokedAt() != null) {
            return toView(scope, existing.orElse(null));
        }
        Instant now = clock.instant();
        consents.revoke(userId, scope, now);
        if (scope == ConsentScope.HELP) {
            helps.anonymizeClosedByRequester(userId, now);
            helpRedis.offline(userId);
        }
        audit.record(userId, "CONSENT_REVOKE", "USER", userId, ip, now);
        return toView(scope, consents.find(userId, scope).orElse(null));
    }

    public boolean hasConsent(long userId, ConsentScope scope) {
        return consents.hasActiveConsent(userId, scope, POLICY_VERSION);
    }

    /** 业务检查点调用：未同意时抛出对应错误码（A0313 / A0314，HTTP 403）。 */
    public void require(long userId, ConsentScope scope) {
        if (!hasConsent(userId, scope)) {
            throw new BizException(scope.requiredErrorCode());
        }
    }

    private static ConsentView toView(ConsentScope scope, ConsentRow row) {
        if (row == null) {
            return new ConsentView(scope, scope.title(), scope.purpose(), scope.dataItems(), scope.revokeEffect(),
                    false, null, null, null);
        }
        boolean granted = row.revokedAt() == null && POLICY_VERSION.equals(row.policyVersion());
        return new ConsentView(scope, scope.title(), scope.purpose(), scope.dataItems(), scope.revokeEffect(),
                granted, row.policyVersion(), row.grantedAt(), row.revokedAt());
    }
}
