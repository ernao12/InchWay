-- 录演示视频前把四个演示账号的上报者信誉设成口播稿里说的样子（只对测试库 inchway_test 执行）。
-- 造历史数据时这些账号的上报被复核通过过，信誉都涨了，所以录之前要重新设：
--   public1、volunteer1  新用户 r = 0.6（α = 3、β = 2）
--   public2              高信誉 r = 0.9（α = 18、β = 2），同 deploy/demo-reputation.sql
--   volunteer2           低信誉 r = 0.2（α = 1、β = 4），同 deploy/demo-reputation.sql
-- Git Bash：docker compose -f deploy/docker-compose.yml --env-file deploy/.env exec -T postgres psql -U inchway -d inchway_test < docs/report/video/capture/video-reputation.sql
INSERT INTO user_reputation (user_id, alpha, beta, updated_at)
SELECT u.id, v.alpha, v.beta, now()
FROM sys_user u
JOIN (VALUES ('public1', 3.0, 2.0),
             ('volunteer1', 3.0, 2.0),
             ('public2', 18.0, 2.0),
             ('volunteer2', 1.0, 4.0)) AS v (username, alpha, beta) USING (username)
ON CONFLICT (user_id) DO UPDATE
  SET alpha = EXCLUDED.alpha, beta = EXCLUDED.beta, updated_at = EXCLUDED.updated_at;

SELECT u.username, COALESCE(r.alpha, 3) AS alpha, COALESCE(r.beta, 2) AS beta,
       round((COALESCE(r.alpha, 3) / (COALESCE(r.alpha, 3) + COALESCE(r.beta, 2)))::numeric, 2) AS reliability
FROM sys_user u LEFT JOIN user_reputation r ON r.user_id = u.id
WHERE u.username IN ('public1', 'volunteer1', 'public2', 'volunteer2')
ORDER BY u.username;
