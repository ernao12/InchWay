-- V2：可信度函数（规划 §6.2.3、§6.2.6）：库里只存 (ℓk, tk)，读取时现算。
-- 必须与 fusion-core 的 FusionEngine.logOddsAt 保持一致，由 CredibilityFunctionDbTest 交叉验证。
-- 时刻 at_time 由应用层从注入的 Clock 传入（铁律 2），函数里不调用 now()，因此可以声明为 IMMUTABLE。

CREATE FUNCTION fn_log_odds_at(
  log_odds                  DOUBLE PRECISION,
  log_odds_at               TIMESTAMPTZ,
  status                    VARCHAR,
  prior                     DOUBLE PRECISION,
  half_life_hours           DOUBLE PRECISION,   -- NULL 表示永久类型
  expected_end_at           TIMESTAMPTZ,        -- NULL 表示没有期限
  at_time                   TIMESTAMPTZ,
  half_life_after_end_hours DOUBLE PRECISION DEFAULT 24
) RETURNS DOUBLE PRECISION
LANGUAGE sql IMMUTABLE PARALLEL SAFE AS $$
  SELECT CASE
    -- 已结束的事件冻结在结束时的值
    WHEN status NOT IN ('PENDING', 'ACTIVE') THEN log_odds
    -- 有期限：到期前不衰减，到期后按 T½_end 衰减
    WHEN expected_end_at IS NOT NULL THEN
      CASE
        WHEN at_time <= GREATEST(log_odds_at, expected_end_at) THEN log_odds
        ELSE ln(prior / (1 - prior)) + (log_odds - ln(prior / (1 - prior)))
             * power(2.0::DOUBLE PRECISION,
                     -(EXTRACT(EPOCH FROM (at_time - GREATEST(log_odds_at, expected_end_at)))::DOUBLE PRECISION
                       / 3600.0 / half_life_after_end_hours))
      END
    -- 永久类型不衰减
    WHEN half_life_hours IS NULL THEN log_odds
    WHEN at_time <= log_odds_at THEN log_odds
    ELSE ln(prior / (1 - prior)) + (log_odds - ln(prior / (1 - prior)))
         * power(2.0::DOUBLE PRECISION,
                 -(EXTRACT(EPOCH FROM (at_time - log_odds_at))::DOUBLE PRECISION / 3600.0 / half_life_hours))
  END
$$;

CREATE FUNCTION fn_credibility(
  log_odds                  DOUBLE PRECISION,
  log_odds_at               TIMESTAMPTZ,
  status                    VARCHAR,
  prior                     DOUBLE PRECISION,
  half_life_hours           DOUBLE PRECISION,
  expected_end_at           TIMESTAMPTZ,
  at_time                   TIMESTAMPTZ,
  half_life_after_end_hours DOUBLE PRECISION DEFAULT 24
) RETURNS DOUBLE PRECISION
LANGUAGE sql IMMUTABLE PARALLEL SAFE AS $$
  SELECT 1.0 / (1.0 + exp(-fn_log_odds_at(log_odds, log_odds_at, status, prior, half_life_hours,
                                         expected_end_at, at_time, half_life_after_end_hours)))
$$;
