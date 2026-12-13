package com.inchway.server.review;

/** 复核结论（规划 §7.3 复核工作台：A 通过、R 驳回、M 合并）。改类、改严重度随“通过”一起提交。 */
public enum ReviewDecision {
    /** 通过：障碍属实。 */
    APPROVE,
    /** 驳回：照片里没有障碍或与描述不符。 */
    REJECT,
    /** 合并：障碍属实，并入审核员指定的已有事件（目前只用于还没融合的上报）。 */
    MERGE
}
