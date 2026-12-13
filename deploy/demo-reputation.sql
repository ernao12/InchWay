-- 答辩演示准备：把两个演示账号的上报者信誉设成演示脚本要的样子（docs/12-部署运维手册.md 第 6.4、6.5 节）。
--   public2    高信誉 r = 0.9（α = 18、β = 2，相当于新用户之后又有 15 次上报被证实）：一个人上报就能让事件生效
--   volunteer2 低信誉 r = 0.2（α = 1、β = 4）：连续上报也停在疑似，上报进复核队列（低信誉）
-- 其他账号保持新用户的 r = 0.6（α = 3、β = 2）。信誉 r = α / (α + β)，每周向新用户的值收缩 2%，演示期间可以忽略。
--
-- 只对开发库（演示库）执行，不是 Flyway 迁移；执行前先启动过一次后端，让演示账号建好。
--   Git Bash：   docker compose -f deploy/docker-compose.yml --env-file deploy/.env exec -T postgres psql -U inchway -d inchway < deploy/demo-reputation.sql
--   PowerShell： Get-Content deploy/demo-reputation.sql | docker compose -f deploy/docker-compose.yml --env-file deploy/.env exec -T postgres psql -U inchway -d inchway
-- 恢复：把下面两行的值都改成 3.0, 2.0 再执行一次，或者用 deploy/reset-dev-db.ps1 清库。

INSERT INTO user_reputation (user_id, alpha, beta, updated_at)
SELECT u.id, v.alpha, v.beta, now()
FROM sys_user u
JOIN (VALUES ('public2', 18.0, 2.0),
             ('volunteer2', 1.0, 4.0)) AS v (username, alpha, beta) USING (username)
ON CONFLICT (user_id) DO UPDATE
  SET alpha = EXCLUDED.alpha, beta = EXCLUDED.beta, updated_at = EXCLUDED.updated_at;

-- 核对：没有信誉记录的账号按新用户算（α = 3、β = 2）
SELECT u.username, u.display_name, COALESCE(r.alpha, 3) AS alpha, COALESCE(r.beta, 2) AS beta,
       round((COALESCE(r.alpha, 3) / (COALESCE(r.alpha, 3) + COALESCE(r.beta, 2)))::numeric, 2) AS reliability
FROM sys_user u
LEFT JOIN user_reputation r ON r.user_id = u.id
WHERE u.username IN ('public1', 'public2', 'volunteer2')
ORDER BY u.username;
