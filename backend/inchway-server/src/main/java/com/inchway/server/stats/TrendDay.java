package com.inchway.server.stats;

import io.swagger.v3.oas.annotations.media.Schema;
import java.time.LocalDate;

/** 趋势图的一天（北京时间）。没有数据的日子也会返回，值为 0。 */
@Schema(description = "趋势图的一天")
public record TrendDay(
        @Schema(description = "日期（北京时间）", example = "2026-11-28") LocalDate day,
        @Schema(description = "当天提交的上报数") long reports,
        @Schema(description = "当天办结的工单数") long ordersClosed,
        @Schema(description = "其中在时限内办结的；当天的整改及时率 = ordersOnTime / ordersClosed") long ordersOnTime) {
}
