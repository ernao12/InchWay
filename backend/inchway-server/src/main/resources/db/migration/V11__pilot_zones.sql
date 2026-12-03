-- 试点片区（规划 v1.28 §5.6）：学校和地铁站相距约 17 公里，试点路网分成互不相连的片区。
-- 试点路网由 network-import 生成的可重复迁移 R__pilot_network.sql 加载，那些行的 zone 不为空；
-- 测试里手工造的路网 zone 为空，重新加载试点路网时不受影响。
CREATE TABLE pilot_zone (
  code VARCHAR(16) PRIMARY KEY,
  name VARCHAR(32) NOT NULL,
  geom GEOMETRY(Polygon, 4326) NOT NULL
);

ALTER TABLE ped_node ADD COLUMN zone VARCHAR(16) REFERENCES pilot_zone (code);
ALTER TABLE ped_edge ADD COLUMN zone VARCHAR(16) REFERENCES pilot_zone (code);
CREATE INDEX idx_ped_node_zone ON ped_node (zone) WHERE zone IS NOT NULL;
CREATE INDEX idx_ped_edge_zone ON ped_edge (zone) WHERE zone IS NOT NULL;

-- 人工封闭的原因（如“直梯暂停使用”），路线说明里给用户看
ALTER TABLE edge_penalty ADD COLUMN note VARCHAR(200);
