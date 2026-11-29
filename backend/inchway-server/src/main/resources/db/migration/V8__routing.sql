-- V8 画像路由（FR-S06、规划 §5.6、§6.3、附录 A）：路网属性代价函数。
-- 代价 c = (L + L_add) × F × ∏ 事件惩罚；F 由 fn_edge_factor 给出，不可通行时为 −1（pgRouting 约定负代价 = 边不存在）。
-- 事件惩罚在路由请求时按当前可信度现算（RouteRepository），不进这里；edge_penalty 表留给人工封闭这类不随时间变化的惩罚。

-- 坡度倍率。s 为沿通行方向的坡度（%），上坡为正；分档 5% / 8.33%（1:12）/ 12.5%（1:8），电动轮椅陡于 16.67%（1:6）不可通行。
CREATE FUNCTION fn_slope_factor(profile TEXT, s DOUBLE PRECISION) RETURNS DOUBLE PRECISION
LANGUAGE sql IMMUTABLE AS $$
  SELECT CASE profile
    WHEN 'WC_M' THEN CASE
      WHEN abs(s) <= 5 THEN 1
      WHEN abs(s) <= 8.33 THEN CASE WHEN s > 0 THEN 1.5 ELSE 1.2 END
      WHEN abs(s) <= 12.5 THEN CASE WHEN s > 0 THEN 3 ELSE 2 END
      ELSE -1 END
    WHEN 'WC_E' THEN CASE
      WHEN abs(s) <= 8.33 THEN 1
      WHEN abs(s) <= 12.5 THEN 1.5
      WHEN abs(s) <= 16.67 THEN 3
      ELSE -1 END
    WHEN 'ELD' THEN CASE
      WHEN abs(s) <= 5 THEN 1 WHEN abs(s) <= 8.33 THEN 1.2 WHEN abs(s) <= 12.5 THEN 1.5 ELSE 2 END
    WHEN 'VI' THEN CASE
      WHEN abs(s) <= 8.33 THEN 1 WHEN abs(s) <= 12.5 THEN 1.1 ELSE 1.2 END
    ELSE CASE  -- STR 婴儿车、LUG 拉杆箱
      WHEN abs(s) <= 5 THEN 1 WHEN abs(s) <= 8.33 THEN 1.1 WHEN abs(s) <= 12.5 THEN 1.3 ELSE 1.6 END
  END
$$;

-- 属性倍率 F（附录 A“边类型与属性”）。dir = 1 表示沿 source → target 走，−1 表示反向。
-- 扶梯按建边方向运行，只能顺着走；过街没有标注信号灯的按无信号灯处理（对视障最不利，偏保守）。
CREATE FUNCTION fn_edge_factor(edge_type TEXT, slope_pct DOUBLE PRECISION, width_m DOUBLE PRECISION,
                               surface TEXT, tactile BOOLEAN, kerb_height_cm DOUBLE PRECISION,
                               signal BOOLEAN, audible_signal BOOLEAN, profile TEXT, dir INT)
RETURNS DOUBLE PRECISION LANGUAGE plpgsql IMMUTABLE AS $$
DECLARE
  wc BOOLEAN := profile IN ('WC_M', 'WC_E');
  f  DOUBLE PRECISION := 1;
  k  DOUBLE PRECISION;
BEGIN
  IF edge_type = 'STAIRS' THEN
    IF wc THEN RETURN -1; END IF;
    f := f * CASE profile WHEN 'STR' THEN 4 WHEN 'LUG' THEN 3 WHEN 'VI' THEN 1.2 WHEN 'ELD' THEN 2.5 ELSE 1 END;
  ELSIF edge_type = 'ESCALATOR' THEN
    IF dir < 0 OR wc OR profile = 'STR' THEN RETURN -1; END IF;
    f := f * 1.5;
  ELSIF edge_type = 'CROSSING' THEN
    IF signal IS TRUE THEN
      IF profile = 'VI' AND audible_signal IS NOT TRUE THEN f := f * 2; END IF;
    ELSE
      f := f * CASE WHEN wc OR profile = 'STR' THEN 1.5 WHEN profile = 'LUG' THEN 1.2
                    WHEN profile = 'VI' THEN 3 WHEN profile = 'ELD' THEN 2 ELSE 1 END;
    END IF;
  END IF;

  -- 台阶、电梯、扶梯是竖向连接，不再按坡度算
  IF edge_type NOT IN ('STAIRS', 'ELEVATOR', 'ESCALATOR') THEN
    k := fn_slope_factor(profile, coalesce(slope_pct, 0) * dir);
    IF k < 0 THEN RETURN -1; END IF;
    f := f * k;
  END IF;

  IF width_m IS NOT NULL AND width_m < 0.9 THEN
    IF wc THEN RETURN -1; END IF;
    f := f * CASE profile WHEN 'STR' THEN 2 WHEN 'LUG' THEN 1.5 ELSE 1 END;
  END IF;

  IF kerb_height_cm IS NOT NULL AND kerb_height_cm > 3 THEN
    IF wc THEN RETURN -1; END IF;
    f := f * CASE WHEN profile IN ('STR', 'LUG', 'ELD') THEN 1.5 ELSE 1 END;
  ELSIF kerb_height_cm IS NOT NULL AND kerb_height_cm >= 1 THEN
    f := f * CASE profile WHEN 'WC_M' THEN 2 WHEN 'WC_E' THEN 1.5 WHEN 'VI' THEN 1 ELSE 1.2 END;
  END IF;

  IF surface IN ('GRAVEL', 'GRASS') THEN
    f := f * CASE WHEN wc THEN 3 WHEN profile = 'VI' THEN 1.5 ELSE 2 END;
  END IF;

  IF profile = 'VI' AND tactile IS TRUE THEN
    f := f * 0.8;
  END IF;
  RETURN f;
END
$$;

-- 路由 SQL 里直接传整行：fn_edge_factor(e, 'WC_M', 1)
CREATE FUNCTION fn_edge_factor(e ped_edge, profile TEXT, dir INT) RETURNS DOUBLE PRECISION
LANGUAGE sql STABLE AS $$
  SELECT fn_edge_factor(e.edge_type, e.slope_pct, e.width_m, e.surface, e.tactile, e.kerb_height_cm,
                        e.signal, e.audible_signal, profile, dir)
$$;

-- 附加等效长度 L_add：电梯候梯 40 m，有信号灯的过街等灯 30 m（各画像相同）。
CREATE FUNCTION fn_edge_extra_m(edge_type TEXT, signal BOOLEAN) RETURNS DOUBLE PRECISION
LANGUAGE sql IMMUTABLE AS $$
  SELECT CASE WHEN edge_type = 'ELEVATOR' THEN 40
              WHEN edge_type = 'CROSSING' AND signal IS TRUE THEN 30
              ELSE 0 END
$$;

-- 路由时按边汇总活事件
CREATE INDEX idx_event_live_edge ON obstacle_event (edge_id)
  WHERE edge_id IS NOT NULL AND status IN ('PENDING', 'ACTIVE');
