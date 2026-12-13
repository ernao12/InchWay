-- W4 统计看板（FR-W06）用到的索引：反复点位榜和整改后复发率要按 previous_event_id 找后继事件，
-- 类型分布和合规统计按首次发现时间筛选，整改及时率按办结时间筛选。
CREATE INDEX idx_event_previous ON obstacle_event (previous_event_id) WHERE previous_event_id IS NOT NULL;
CREATE INDEX idx_event_first_seen ON obstacle_event USING BRIN (first_seen_at);
CREATE INDEX idx_order_closed ON work_order (closed_at) WHERE status = 'CLOSED';
