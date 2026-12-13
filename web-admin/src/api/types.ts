/**
 * 接口类型。schema.d.ts 由后端 OpenAPI 生成（npm run api:types），这里只起别名、不手写字段（铁律 6）。
 * 后端接口改了以后：启动后端 → npm run api:types → npm run typecheck。
 */
import type { components } from './schema'

type Schemas = components['schemas']

export type UserView = Schemas['UserView']
export type LoginResult = Schemas['LoginResult']
export type MapEvent = Schemas['MapEventView']
export type EventExtent = Schemas['EventExtentView']
export type ObstacleType = Schemas['ObstacleTypeView']

export type EventTimeline = Schemas['EventTimelineView']
export type TimelineEvidence = Schemas['TimelineEvidence']
export type CurvePoint = Schemas['CurvePoint']

export type DemoClockView = Schemas['DemoClockView']
/**
 * 三项都可选（按“先复位、再向前跳、再设倍速”组合）。这种没有任何必填字段的请求体，OpenAPI 里没有 required 列表，
 * 生成类型时的 --properties-required-by-default 会把字段都当成必填，所以这里用 Partial 还原。
 */
export type DemoClockRequest = Partial<Schemas['DemoClockRequest']>

export type ReviewTaskSummary = Schemas['ReviewTaskSummary']
export type ReviewQueuePage = Schemas['PageResultReviewTaskSummary']
export type ReviewTaskDetail = Schemas['ReviewTaskDetail']
export type ReviewReason = ReviewTaskSummary['reasons'][number]
export type DecisionRequest = Schemas['DecisionRequest']
export type DecisionResult = Schemas['DecisionResult']
export type OriginalPhotoView = Schemas['OriginalPhotoView']

export type WorkOrderSummary = Schemas['WorkOrderSummary']
export type WorkOrderPage = Schemas['PageResultWorkOrderSummary']
export type WorkOrderDetail = Schemas['WorkOrderDetail']
export type WorkOrderStatus = WorkOrderSummary['status']
export type WorkOrderAction = WorkOrderDetail['allowedActions'][number]
export type OrgView = Schemas['OrgView']

// 用户与角色、志愿者审核（/system/users、/volunteers）
export type AdminUserView = Schemas['AdminUserView']
export type AdminUserPage = Schemas['PageResultAdminUserView']
export type ChangeRoleRequest = Schemas['ChangeRoleRequest']
export type UserRole = ChangeRoleRequest['role']
export type VolunteerView = Schemas['AdminView']
export type VolunteerPage = Schemas['PageResultAdminView']
export type VolunteerStatus = VolunteerView['status']

// 统计看板（FR-W06）
export type KpiView = Schemas['KpiView']
export type TrendDay = Schemas['TrendDay']
export type TypeCount = Schemas['TypeCount']
export type HexView = Schemas['HexView']
export type HexCell = Schemas['HexCell']
export type RecurrentPoint = Schemas['RecurrentPoint']
export type ComplianceRow = Schemas['ComplianceRow']

/** 请求声明的坐标系（铁律 1）。OSM 底图用 WGS84；换成高德底图后改用 GCJ02。 */
export type Crs = 'GCJ02' | 'WGS84'

// 试点路网（管理端路网图层）
export type NetworkData = Schemas['NetworkView']
export type NetworkZone = Schemas['ZoneView']
export type NetworkEdge = Schemas['EdgeView']
export type NetworkNode = Schemas['NodeView']
