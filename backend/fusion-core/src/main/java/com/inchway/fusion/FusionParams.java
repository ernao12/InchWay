package com.inchway.fusion;

import java.time.Duration;
import java.util.Objects;

/**
 * 融合层参数，默认值见规划 §6.2.8。Web 端可以在线调整（FR-W09），调整后对活着的事件调用
 * {@link FusionEngine#reschedule(ObstacleEvent)} 重新求解状态跃迁时刻。
 *
 * @param thetaOn           疑似 → 生效阈值 θ_on
 * @param thetaKeep         保持生效阈值 θ_keep（跌破则回到疑似）
 * @param thetaOff          失效阈值 θ_off
 * @param wReport           上报中信誉项的权重 w_u
 * @param wAi               上报中 AI 项的权重 w_a（用户和 AI 看的是同一张照片，打折）
 * @param wConfirm          确认的权重 w_c
 * @param wDeny             否认的权重 w_d
 * @param maxDelta          单条证据对数几率变化的上限 L_max
 * @param gamma             同一用户重复证据的折扣 γ
 * @param diversityWindow   多样性折扣的时间窗口
 * @param reviewApproveProb 复核通过后的可信度下限
 * @param reviewRejectProb  复核驳回后的可信度上限
 * @param resolvedProb      工单验收后的可信度
 * @param halfLifeAfterEnd  有期限事件到期后的半衰期 T½_end
 * @param maxExpectedEnd    预计结束时间最长取首次发现后多久
 */
public record FusionParams(
        double thetaOn,
        double thetaKeep,
        double thetaOff,
        double wReport,
        double wAi,
        double wConfirm,
        double wDeny,
        double maxDelta,
        double gamma,
        Duration diversityWindow,
        double reviewApproveProb,
        double reviewRejectProb,
        double resolvedProb,
        Duration halfLifeAfterEnd,
        Duration maxExpectedEnd) {

    public FusionParams {
        if (!(0 < thetaOff && thetaOff < thetaKeep && thetaKeep < thetaOn && thetaOn < 1)) {
            throw new IllegalArgumentException("阈值必须满足 0 < θ_off < θ_keep < θ_on < 1");
        }
        if (wReport < 0 || wAi < 0 || wConfirm < 0 || wDeny < 0) {
            throw new IllegalArgumentException("证据权重不能为负");
        }
        if (!(maxDelta > 0)) {
            throw new IllegalArgumentException("L_max 必须为正");
        }
        if (!(gamma > 0 && gamma <= 1)) {
            throw new IllegalArgumentException("γ 必须在 (0, 1] 内");
        }
        requirePositive(diversityWindow, "diversityWindow");
        requirePositive(halfLifeAfterEnd, "halfLifeAfterEnd");
        requirePositive(maxExpectedEnd, "maxExpectedEnd");
        if (!(reviewApproveProb >= thetaOn && reviewApproveProb < 1)) {
            throw new IllegalArgumentException("复核通过的可信度下限必须不低于 θ_on");
        }
        if (!(reviewRejectProb > 0 && reviewRejectProb < thetaOff)) {
            throw new IllegalArgumentException("复核驳回的可信度上限必须低于 θ_off");
        }
        if (!(resolvedProb > 0 && resolvedProb < thetaOff)) {
            throw new IllegalArgumentException("工单验收后的可信度必须低于 θ_off");
        }
    }

    /** 规划 §6.2.8 的默认参数。 */
    public static FusionParams defaults() {
        return new FusionParams(
                0.75, 0.60, 0.40,
                1.0, 0.6, 0.8, 1.0,
                3.0,
                0.2, Duration.ofHours(24),
                0.95, 0.05, 0.02,
                Duration.ofHours(24),
                Duration.ofDays(90));
    }

    private static void requirePositive(Duration d, String name) {
        Objects.requireNonNull(d, name);
        if (d.isZero() || d.isNegative()) {
            throw new IllegalArgumentException(name + " 必须为正");
        }
    }
}
