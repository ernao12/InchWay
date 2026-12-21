/**
 * 接口类型。schema.d.ts 由后端 OpenAPI 生成（npm run api:types），这里只起别名、不手写字段（铁律 6）。
 * 后端接口改了以后：启动后端 → npm run api:types → npm run type-check。
 */
import type { components } from './schema'

type Schemas = components['schemas']

export type UserView = Schemas['UserView']
export type LoginResult = Schemas['LoginResult']
export type ReportView = Schemas['ReportView']
export type AiView = Schemas['AiView']
export type ReportPage = Schemas['PageResultReportView']
export type SubmitRequest = Schemas['SubmitRequest']
export type SubmitResult = Schemas['SubmitResult']
export type MyReportSummary = Schemas['MyReportSummary']
export type ReportTimeline = Schemas['ReportTimelineView']
export type ReportTimelineStep = Schemas['ReportTimelineStep']
export type ObstacleType = Schemas['ObstacleTypeView']

/** 请求声明的坐标系（铁律 1）。上报统一取 WGS-84 定位并声明 WGS84，由后端在 API 边界处理。 */
export type Crs = 'GCJ02' | 'WGS84'

// 求助（FR-U08 志愿者模式）
export type HelpView = Schemas['HelpView']
export type HelpStatus = HelpView['status']
export type NearbyHelpView = Schemas['NearbyHelpView']
export type PresenceView = Schemas['PresenceView']
export type ApplicationView = Schemas['ApplicationView']
export type NeedType = Schemas['ApplyRequest']['skills'][number]

// 路线页（FR-U07）
export type Profile = Schemas['PlanRequest']['profile']
export type PlanRequest = Schemas['PlanRequest']
export type RoutePlan = Schemas['RoutePlan']
export type RouteView = Schemas['RouteView']
export type RouteSegment = Schemas['RouteSegment']
export type RouteEvent = Schemas['RouteEvent']
export type StationChoice = Schemas['StationChoice']
export type StationView = Schemas['StationView']
export type PilotZoneView = Schemas['PilotZoneView']
export type PlaceSuggestion = Schemas['PlaceSuggestion']

// 附近障碍和“还在吗？”（FR-U05、FR-U06）
export type NearbyEvent = Schemas['NearbyEventView']
export type EventDetail = Schemas['EventDetailView']
export type FeedbackResult = Schemas['FeedbackResult']
export type EventStatus = EventDetail['status']

// 隐私与单独同意（SEC-05）
export type ConsentView = Schemas['ConsentView']
export type ConsentScope = ConsentView['scope']
