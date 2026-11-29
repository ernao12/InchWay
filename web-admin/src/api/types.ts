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

export type ReviewTaskSummary = Schemas['ReviewTaskSummary']
export type ReviewQueuePage = Schemas['PageResultReviewTaskSummary']
export type ReviewTaskDetail = Schemas['ReviewTaskDetail']
export type ReviewReason = ReviewTaskSummary['reasons'][number]
export type DecisionRequest = Schemas['DecisionRequest']
export type DecisionResult = Schemas['DecisionResult']
export type OriginalPhotoView = Schemas['OriginalPhotoView']

/** 请求声明的坐标系（铁律 1）。OSM 底图用 WGS84；换成高德底图后改用 GCJ02。 */
export type Crs = 'GCJ02' | 'WGS84'
