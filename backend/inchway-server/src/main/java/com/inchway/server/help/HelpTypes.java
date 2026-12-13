package com.inchway.server.help;

/** 求助用到的枚举（规划 §7.1 求助状态机、FR-U08 求助类型）。 */
public final class HelpTypes {

    private HelpTypes() {
    }

    /** 求助状态。BROADCASTING、MATCHED、IN_SERVICE 是“进行中”。 */
    public enum Status {
        BROADCASTING, MATCHED, IN_SERVICE, FINISHED, CANCELLED, ESCALATED;

        public boolean isOpen() {
            return this == BROADCASTING || this == MATCHED || this == IN_SERVICE;
        }
    }

    /** 求助类型：就近线下帮忙（FR-H04）。 */
    public enum NeedType {
        GUIDE_CROSSING("引导过街"),
        FIND_ENTRANCE("找出入口"),
        CARRY("搬抬"),
        OTHER("其他");

        private final String label;

        NeedType(String label) {
            this.label = label;
        }

        public String label() {
            return label;
        }
    }

    /** 当前用户在这个求助里的身份。 */
    public enum Party {
        REQUESTER, VOLUNTEER
    }
}
