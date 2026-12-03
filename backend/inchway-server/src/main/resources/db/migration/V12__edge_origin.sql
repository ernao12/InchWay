-- 路网边的来源（规划 v1.28 §5.6）：OSM 里画的路、GAP 补缺口的连接线、STATION 车站建模（出入口接入、楼梯、电梯）、
-- MANUAL 人工核实后补的连接（如 OSM 里没画的人行横道）。测试里手工造的边为空。
ALTER TABLE ped_edge ADD COLUMN origin VARCHAR(16) CHECK (origin IN ('OSM', 'GAP', 'STATION', 'MANUAL'));
