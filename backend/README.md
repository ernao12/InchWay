# backend：寸步无碍后端

Maven 多模块，模块划分见规划 §4.4。Java 17。

| 模块 | 内容 | 状态 |
|---|---|---|
| `fusion-core` | ★ 可信度融合引擎（规划 §6.2）：对数几率融合、类型半衰期衰减、迟滞状态机、有期限事件、上报者信誉。纯 Java，不依赖 Spring（铁律 3），生产与仿真共用 | 已完成，30 个单元测试 |
| `inchway-common` | 统一响应、异常、错误码、坐标转换 `CoordTransformer` | 待建 |
| `fusion-sim` | 仿真回放命令行（规划 §6.2.9） | 待建 |
| `inchway-server` | Spring Boot 应用 | 待建 |

## 构建与测试

```bash
mvn -f backend/pom.xml verify          # 编译、运行全部单元测试、打包
mvn -f backend/pom.xml -pl fusion-core test
```

本机没有装 Maven 时，可以直接用 `~/.m2/wrapper` 里缓存的 Maven（加 `-o` 离线构建，不下载任何东西）：

```bash
M="$HOME/.m2/wrapper/dists/apache-maven-3.9.16-bin/5grr65jo27hi51sujmtcldfovl/apache-maven-3.9.16/bin/mvn"
"$M" -o -f backend/pom.xml verify
```

`mvnw`（Maven Wrapper）还没加：生成它需要下载 `maven-wrapper-plugin`。国内复现时在 `~/.m2/settings.xml` 里配阿里云镜像（规划 §4.11）。

## fusion-core 怎么用

```java
VirtualClock clock = new VirtualClock(Instant.parse("2026-12-01T00:00:00Z"));   // 生产环境注入系统 Clock
FusionEngine engine = new FusionEngine(FusionParams.defaults(), clock);

ObstacleEvent e = engine.newEvent(TypeParams.of("A01", Duration.ofHours(2)));
engine.apply(e, Evidence.report(userId, reputation.reliability(), aiProb));   // 返回 EvidenceRecord，存进 obstacle_evidence
double p = engine.credibility(e);                                              // 惰性计算当前可信度

// 定时任务：WHERE next_transition_at <= now
TickOutcome o = engine.tick(e);   // statusChanged → 刷新路网惩罚；expectedEndReached → 推送主动求证
```

- 时间只从注入的 `Clock` 读取（铁律 2）；仿真和测试用 `VirtualClock` 推进虚拟时间。
- 引擎不是线程安全的：同一事件的并发更新由服务端用乐观锁串行化。
- 结束的事件（失效、驳回、办结）不再接收证据，新证据由关联层新建事件并记录 `previous_event_id`（§6.2.1）。
- 参数默认值与规划 §6.2.8 一致；`FusionEngineSelfCheckTest` 复现了规划里的五个参数自检算例，改参数时要同步更新规划。
