package com.inchway.server.privacy;

import com.inchway.common.api.ErrorCode;
import java.util.List;

/**
 * 敏感个人信息的单独同意范围（SRS SEC-05、OI-06）。文案由服务端统一维护，客户端直接展示。
 */
public enum ConsentScope {

    HELP(
            "求助与位置共享",
            "用于发起求助、匹配附近志愿者、服务中共享实时位置以及志愿者上线接单。",
            List.of(
                    "发起求助时的位置（求助结束后只保留约 200 米精度）",
                    "求助类型和备注（备注加密存储）",
                    "求助进行中双方的实时位置（只放缓存，求助结束即删除）",
                    "志愿者在线时的位置（只放缓存，60 秒没有心跳即删除）"),
            "撤回后不能发起求助，也不能上线接单；你以前发起的求助会抹去备注，只留约 200 米精度的位置。",
            ErrorCode.CONSENT_REQUIRED_HELP),

    PROFILE(
            "残障状况与出行画像",
            "用于按轮椅、视障、老年/助行器画像规划无障碍路线，以及识别辅助对象账号身份。",
            List.of(
                    "按轮椅（WC_M、WC_E）、视障（VI）、老年/助行器（ELD）画像规划路线时处理的出行画像",
                    "辅助对象账号的身份"),
            "撤回后只能用婴儿车、拉杆箱画像规划路线。辅助对象账号的身份要注销账号才能删除，请联系运营。",
            ErrorCode.CONSENT_REQUIRED_PROFILE);

    private final String title;
    private final String purpose;
    private final List<String> dataItems;
    private final String revokeEffect;
    private final ErrorCode requiredErrorCode;

    ConsentScope(String title, String purpose, List<String> dataItems, String revokeEffect,
                 ErrorCode requiredErrorCode) {
        this.title = title;
        this.purpose = purpose;
        this.dataItems = dataItems;
        this.revokeEffect = revokeEffect;
        this.requiredErrorCode = requiredErrorCode;
    }

    public String title() {
        return title;
    }

    public String purpose() {
        return purpose;
    }

    public List<String> dataItems() {
        return dataItems;
    }

    public String revokeEffect() {
        return revokeEffect;
    }

    public ErrorCode requiredErrorCode() {
        return requiredErrorCode;
    }
}
