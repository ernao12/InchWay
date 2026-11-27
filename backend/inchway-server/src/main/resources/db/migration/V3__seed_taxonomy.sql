-- V3：分类体系 v1.0 种子数据（规划 §3.3），由 data/taxonomy/obstacle-types.json 生成。
-- 以后新增或调整类型写新的迁移脚本，不改这个文件（铁律 4）；DatabaseMigrationDbTest 校验库里的数据与 JSON 一致。

INSERT INTO obstacle_type
  (code, category, name, example, default_severity, half_life_hours, prior, affects_routing, profile_effect)
VALUES
  ('A01', 'A', '盲道被车辆占压', '共享单车、电动车停在盲道上', 3, 2, 0.3, TRUE, '{"WC_M":1.5,"WC_E":1.5,"STR":1.3,"LUG":1.2,"VI":3,"ELD":1.2}'::jsonb),
  ('A02', 'A', '盲道被摊位或杂物占用', '摊位、垃圾桶、快递堆放', 3, 12, 0.3, TRUE, '{"WC_M":1.5,"WC_E":1.5,"STR":1.3,"LUG":1.2,"VI":3,"ELD":1.2}'::jsonb),
  ('A03', 'A', '盲道中断或缺失', '断头盲道、路口不衔接', 3, NULL, 0.3, TRUE, '{"WC_M":1,"WC_E":1,"STR":1,"LUG":1,"VI":2.5,"ELD":1}'::jsonb),
  ('A04', 'A', '盲道破损或松动', '砖块缺失、翘起', 2, 720, 0.3, TRUE, '{"WC_M":1.2,"WC_E":1.1,"STR":1.2,"LUG":1.2,"VI":2,"ELD":1.5}'::jsonb),
  ('A05', 'A', '盲道导向错误', '通向树池、电线杆、墙体', 4, NULL, 0.3, TRUE, '{"WC_M":1,"WC_E":1,"STR":1,"LUG":1,"VI":4,"ELD":1}'::jsonb),
  ('B01', 'B', '缘石坡道缺失', '路口只有路缘石台阶', 4, NULL, 0.3, TRUE, '{"WC_M":"BLOCK","WC_E":"BLOCK","STR":3,"LUG":2,"VI":1,"ELD":2}'::jsonb),
  ('B02', 'B', '坡道坡度超标', '实测陡于 1:12', 3, NULL, 0.3, TRUE, '{"WC_M":"SLOPE_RULE","WC_E":1.5,"STR":1.5,"LUG":1.3,"VI":1,"ELD":1.5}'::jsonb),
  ('B03', 'B', '坡口高差过大', '坡道与车行道之间有明显台阶', 3, NULL, 0.3, TRUE, '{"WC_M":3,"WC_E":2,"STR":1.5,"LUG":1.5,"VI":1,"ELD":1.5}'::jsonb),
  ('B04', 'B', '坡道被阻挡', '车辆或杂物堵住坡道口', 4, 3, 0.3, TRUE, '{"WC_M":"BLOCK","WC_E":"BLOCK","STR":3,"LUG":2,"VI":1.5,"ELD":1.5}'::jsonb),
  ('B05', 'B', '台阶无替代坡道', '只有台阶，没有坡道或电梯', 4, NULL, 0.3, TRUE, '{"WC_M":"BLOCK","WC_E":"BLOCK","STR":3,"LUG":2.5,"VI":1.2,"ELD":2}'::jsonb),
  ('C01', 'C', '人行道被占、净宽不足', '机动车违停、店铺外摆占道', 3, 6, 0.3, TRUE, '{"WC_M":2,"WC_E":2,"STR":1.8,"LUG":1.5,"VI":2,"ELD":1.5}'::jsonb),
  ('C02', 'C', '施工围挡或临时封闭', '道路施工', 4, 168, 0.3, TRUE, '{"WC_M":"BLOCK","WC_E":"BLOCK","STR":"BLOCK","LUG":"BLOCK","VI":"BLOCK","ELD":"BLOCK"}'::jsonb),
  ('C03', 'C', '路面坑洼、井盖缺失或松动', '坑洞、井盖', 5, 168, 0.3, TRUE, '{"WC_M":3,"WC_E":2,"STR":2,"LUG":1.5,"VI":3,"ELD":2}'::jsonb),
  ('C04', 'C', '积水、结冰、湿滑', '雨后、冬季', 3, 3, 0.3, TRUE, '{"WC_M":2,"WC_E":1.5,"STR":1.5,"LUG":1.3,"VI":2,"ELD":2.5}'::jsonb),
  ('C05', 'C', '悬空或低矮障碍', '树枝、广告牌下沿低于 2 m', 4, 168, 0.3, TRUE, '{"WC_M":1,"WC_E":1,"STR":1,"LUG":1,"VI":4,"ELD":1.2}'::jsonb),
  ('D01', 'D', '无障碍电梯停用或检修', '地铁站、天桥电梯', 4, 24, 0.3, TRUE, '{"WC_M":"BLOCK","WC_E":"BLOCK","STR":5,"LUG":4,"VI":1,"ELD":3}'::jsonb),
  ('D02', 'D', '无障碍卫生间不可用', '锁闭、挪作他用', 2, 168, 0.3, FALSE, '{"WC_M":1,"WC_E":1,"STR":1,"LUG":1,"VI":1,"ELD":1}'::jsonb),
  ('D03', 'D', '过街提示音装置故障', '盲人过街提示音不响', 3, 336, 0.3, TRUE, '{"WC_M":1,"WC_E":1,"STR":1,"LUG":1,"VI":2,"ELD":1}'::jsonb),
  ('D04', 'D', '扶手缺失或损坏', '坡道、台阶扶手', 2, 720, 0.3, TRUE, '{"WC_M":1.2,"WC_E":1,"STR":1,"LUG":1,"VI":1.5,"ELD":2}'::jsonb),
  ('E99', 'E', '其他（需人工判定）', '—', 2, 72, 0.3, TRUE, '{"WC_M":1.2,"WC_E":1.2,"STR":1.2,"LUG":1.2,"VI":1.2,"ELD":1.2}'::jsonb);
