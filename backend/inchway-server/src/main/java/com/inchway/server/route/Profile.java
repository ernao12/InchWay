package com.inchway.server.route;

/** 出行画像（附录 A）。与 edge_penalty.profile、obstacle_type.profile_effect 的键一致。 */
public enum Profile {
    WC_M("手动轮椅"),
    WC_E("电动轮椅"),
    STR("婴儿车"),
    LUG("拉杆箱"),
    VI("视障"),
    ELD("老年");

    private final String label;

    Profile(String label) {
        this.label = label;
    }

    public String label() {
        return label;
    }

    public boolean wheelchair() {
        return this == WC_M || this == WC_E;
    }
}
