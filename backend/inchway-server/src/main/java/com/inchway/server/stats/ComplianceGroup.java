package com.inchway.server.stats;

import java.util.List;

/** 合规统计的分组（FR-W06）：盲道连续性、坡道、电梯。 */
public enum ComplianceGroup {
    TACTILE("盲道连续性", List.of("A03", "A05")),
    RAMP("坡道", List.of("B01", "B02", "B03", "B04")),
    ELEVATOR("电梯", List.of("D01"));

    private final String label;
    private final List<String> typeCodes;

    ComplianceGroup(String label, List<String> typeCodes) {
        this.label = label;
        this.typeCodes = typeCodes;
    }

    public String label() {
        return label;
    }

    public List<String> typeCodes() {
        return typeCodes;
    }
}
