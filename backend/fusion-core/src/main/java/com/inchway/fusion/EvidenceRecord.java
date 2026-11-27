package com.inchway.fusion;

import java.time.Instant;

/**
 * 融合后的证据记录，对应 obstacle_evidence 表（规划 §5.3）。
 *
 * <p>每条记录都留下权重和对数几率的变化量，Web 端的可信度时间线用它解释每一步（FR-W04）。
 *
 * @param kind          证据类型
 * @param userId        提供证据的用户；复核、验收类为 null
 * @param reliability   当时的用户信誉 r_u
 * @param aiProb        校准后的 AI 概率，只有上报有
 * @param weight        多样性折扣后的权重 γ^(k−1)；复核、验收类为 1
 * @param deltaLogOdds  本条证据实际带来的对数几率变化 Δℓ（已截断）
 * @param logOddsAfter  处理后的对数几率 ℓ'
 * @param statusAfter   处理后的状态
 * @param createdAt     处理时刻
 */
public record EvidenceRecord(
        EvidenceKind kind,
        Long userId,
        double reliability,
        Double aiProb,
        double weight,
        double deltaLogOdds,
        double logOddsAfter,
        EventStatus statusAfter,
        Instant createdAt) {
}
