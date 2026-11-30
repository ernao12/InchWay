package com.inchway.server.help;

import com.inchway.server.help.HelpTypes.NeedType;
import com.inchway.server.help.HelpTypes.Party;
import com.inchway.server.help.HelpTypes.Status;
import io.swagger.v3.oas.annotations.media.Schema;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Size;
import java.time.OffsetDateTime;

/** 求助接口的请求与响应。坐标按请求的 crs 声明的坐标系（GCJ02 默认，鸿蒙端用 WGS84）。 */
public final class HelpDtos {

    private HelpDtos() {
    }

    @Schema(description = "发起求助")
    public record CreateRequest(
            @Schema(description = "经度") double lng,
            @Schema(description = "纬度") double lat,
            @Schema(description = "坐标系：GCJ02（默认）或 WGS84", nullable = true) String crs,
            @Schema(description = "求助类型") @NotNull NeedType needType,
            @Schema(description = "补充说明，最多 200 字", nullable = true) @Size(max = 200) String note) {
    }

    @Schema(description = "上报位置（志愿者在线心跳，或求助进行中的位置共享）")
    public record LocationRequest(
            @Schema(description = "经度") double lng,
            @Schema(description = "纬度") double lat,
            @Schema(description = "坐标系：GCJ02（默认）或 WGS84", nullable = true) String crs) {
    }

    @Schema(description = "一个求助（求助者和接单志愿者看到的内容）")
    public record HelpView(
            @Schema(description = "求助编号") long id,
            @Schema(description = "状态") Status status,
            @Schema(description = "求助类型") NeedType needType,
            @Schema(description = "求助类型名称") String needLabel,
            @Schema(description = "补充说明", nullable = true) String note,
            @Schema(description = "当前用户的身份") Party party,
            @Schema(description = "当前广播半径（米）") int radiusM,
            @Schema(description = "求助者昵称") String requesterName,
            @Schema(description = "接单志愿者昵称", nullable = true) String volunteerName,
            @Schema(description = "求助者位置：广播中为发起时的位置，接单后为最新共享的位置（按 crs）") double lng,
            @Schema(description = "求助者位置纬度（按 crs）") double lat,
            @Schema(description = "对方最新共享的位置（按 crs）；还没有时为 null", nullable = true) PointView counterpart,
            @Schema(description = "双方距离（米）；不知道对方位置时为 null", nullable = true) Double distanceM,
            @Schema(description = "坐标系") String crs,
            @Schema(description = "发起时间") OffsetDateTime createdAt,
            @Schema(description = "接单时间", nullable = true) OffsetDateTime matchedAt,
            @Schema(description = "到达时间", nullable = true) OffsetDateTime arrivedAt,
            @Schema(description = "结束时间", nullable = true) OffsetDateTime finishedAt) {
    }

    @Schema(description = "一个点")
    public record PointView(double lng, double lat) {
    }

    @Schema(description = "发起求助的结果")
    public record CreateResult(
            @Schema(description = "求助") HelpView help,
            @Schema(description = "这次收到推送的在线志愿者人数（1 公里内）") int notified) {
    }

    @Schema(description = "志愿者附近正在广播的求助（推送断线时轮询用）")
    public record NearbyHelpView(
            @Schema(description = "求助编号") long id,
            @Schema(description = "求助类型") NeedType needType,
            @Schema(description = "求助类型名称") String needLabel,
            @Schema(description = "补充说明", nullable = true) String note,
            @Schema(description = "离志愿者的距离（米）") double distanceM,
            @Schema(description = "求助者位置（按 crs）") double lng,
            @Schema(description = "求助者位置纬度（按 crs）") double lat,
            @Schema(description = "发起时间") OffsetDateTime createdAt) {
    }

    @Schema(description = "志愿者在线状态")
    public record PresenceView(
            @Schema(description = "是否在线（60 秒内有心跳）") boolean online,
            @Schema(description = "心跳间隔建议（秒）") int heartbeatSeconds) {
    }
}
