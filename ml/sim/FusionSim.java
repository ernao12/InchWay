import com.inchway.fusion.EventStatus;
import com.inchway.fusion.Evidence;
import com.inchway.fusion.EvidenceKind;
import com.inchway.fusion.EvidenceRecord;
import com.inchway.fusion.FusionEngine;
import com.inchway.fusion.FusionParams;
import com.inchway.fusion.ObstacleEvent;
import com.inchway.fusion.Reputation;
import com.inchway.fusion.TypeParams;

import java.io.BufferedReader;
import java.io.BufferedWriter;
import java.io.IOException;
import java.io.UncheckedIOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.ZoneId;
import java.time.ZoneOffset;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.PriorityQueue;
import java.util.Set;
import java.util.SplittableRandom;

/**
 * 实验二（规划 §6.2.9）：用线上同一份融合引擎（fusion-core）以虚拟时间回放 gen_world.py 生成的世界，
 * 和三个基线、五个消融、两个半衰期设错的版本对比。每个方法各自回放一遍同一个世界（共同随机数），
 * 路过的人看到的是这个方法当时的状态（有事件才会被问“还在吗”），所以行为和方法是闭环的。
 *
 * <p>输出每个方法在每个路段上“生效”状态的变化（method、site、t、active），指标由 exp2_report.py 计算。
 * 不需要 Maven 模块，用 Java 17 的单文件运行方式（仓库根目录，先打出 fusion-core 的 jar）：
 * <pre>
 *   java -cp backend/fusion-core/target/fusion-core-0.1.0-SNAPSHOT.jar ml/sim/FusionSim.java world.tsv out.tsv
 * </pre>
 */
public class FusionSim {

    static final Instant T0 = Instant.parse("2026-01-05T00:00:00Z");
    static final double HOUR = 3600;
    static final List<String> ALL = List.of("FULL", "B1", "B2", "B3", "NO_DECAY", "NO_REP", "NO_CAL", "NO_DIV",
            "NO_HYST", "HL_X0.5", "HL_X2");
    /** 类型半衰期（小时，取自 data/taxonomy/obstacle-types.json）；null 表示永久。 */
    static final Map<String, Double> HALF_LIFE_H = new HashMap<>(Map.of("A01", 2.0, "D01", 24.0));

    record Obstacle(String type, double start, double end) {
    }

    /** P：普通路过；F：伪造上报（恶意用户或女巫账号）。 */
    record Arrival(char rec, double t, int site, int user, double u1, double u2, String type,
                   double aiRaw, double aiCal, double aiRawNeg, double aiCalNeg) {
    }

    static final Map<String, String> P = new HashMap<>();
    static int sites;
    static char[] kind;
    static double[] accuracy;
    static List<Obstacle>[] truth;
    static final List<Arrival> arrivals = new ArrayList<>();
    static double end;

    public static void main(String[] args) throws IOException {
        if (args.length < 2) {
            System.err.println("用法：java -cp fusion-core.jar FusionSim.java world.tsv out.tsv [方法,方法…]");
            System.exit(2);
        }
        read(Path.of(args[0]));
        List<String> methods = args.length > 2 ? List.of(args[2].split(",")) : ALL;
        try (BufferedWriter w = Files.newBufferedWriter(Path.of(args[1]), StandardCharsets.UTF_8)) {
            w.write("method\tsite\tt\tactive\n");
            for (String name : methods) {
                Log log = new Log(name, w);
                Method m = create(name, log);
                Stats s = run(m);
                w.write("#stats\t" + name + "\t" + s + "\n");
            }
        }
    }

    // ------------------------------------------------------------------ 读世界

    @SuppressWarnings("unchecked")
    static void read(Path path) throws IOException {
        Map<Integer, Character> kinds = new HashMap<>();
        Map<Integer, Double> acc = new HashMap<>();
        try (BufferedReader r = Files.newBufferedReader(path, StandardCharsets.UTF_8)) {
            String header = r.readLine();
            for (String kv : header.substring(1).trim().split(" ")) {
                String[] p = kv.split("=", 2);
                P.put(p[0], p[1]);
            }
            sites = Integer.parseInt(P.get("sites"));
            end = Double.parseDouble(P.get("days")) * 24 * HOUR;
            truth = new List[sites];
            for (int i = 0; i < sites; i++) {
                truth[i] = new ArrayList<>();
            }
            String line;
            while ((line = r.readLine()) != null) {
                String[] f = line.split("\t");
                switch (f[0]) {
                    case "U" -> {
                        kinds.put(Integer.parseInt(f[1]), f[2].charAt(0));
                        acc.put(Integer.parseInt(f[1]), Double.parseDouble(f[3]));
                    }
                    case "O" -> truth[Integer.parseInt(f[1])].add(new Obstacle(f[2], Double.parseDouble(f[3]),
                            f[4].equals("inf") ? Double.POSITIVE_INFINITY : Double.parseDouble(f[4])));
                    case "P" -> arrivals.add(new Arrival('P', d(f[1]), i(f[2]), i(f[3]), d(f[4]), d(f[5]), null,
                            d(f[6]), d(f[7]), d(f[8]), d(f[9])));
                    case "F" -> arrivals.add(new Arrival('F', d(f[1]), i(f[2]), i(f[3]), 0, 0, f[4],
                            d(f[5]), d(f[6]), 0, 0));
                    default -> throw new IllegalArgumentException("看不懂的行：" + line);
                }
            }
        }
        int users = Integer.parseInt(P.get("users"));
        kind = new char[users];
        accuracy = new double[users];
        kinds.forEach((u, k) -> kind[u] = k);
        acc.forEach((u, a) -> accuracy[u] = a);
    }

    static double d(String s) {
        return Double.parseDouble(s);
    }

    static int i(String s) {
        return Integer.parseInt(s);
    }

    static double param(String key) {
        return Double.parseDouble(P.get(key));
    }

    static Obstacle present(int site, double t) {
        for (Obstacle o : truth[site]) {
            if (o.start <= t && t < o.end) {
                return o;
            }
        }
        return null;
    }

    // ------------------------------------------------------------------ 回放

    static final class Stats {
        int reports;
        int fakeReports;
        int confirms;
        int denies;
        int events;
        int reviews;

        @Override
        public String toString() {
            return "reports=" + reports + " fake_reports=" + fakeReports + " confirms=" + confirms + " denies="
                    + denies + " events=" + events + " reviews=" + reviews;
        }
    }

    static Stats run(Method m) {
        double pRespond = param("p_respond");
        double pReport = param("p_report");
        double pFalseH = param("p_false_h");
        double pFalseC = param("p_false_c");
        Stats s = m.stats();
        for (Arrival a : arrivals) {
            m.advance(a.t);
            Obstacle o = present(a.site, a.t);
            if (a.rec == 'F') {
                if (o != null) {
                    continue; // 只在没有障碍的地方伪造
                }
                if (m.live(a.site)) {
                    m.confirm(a.t, a.site, a.user);
                    s.confirms++;
                } else {
                    m.report(a.t, a.site, a.user, a.type, a.aiRaw, a.aiCal, false);
                    s.reports++;
                    s.fakeReports++;
                }
                continue;
            }
            char k = kind[a.user];
            boolean bad = k == 'M' || k == 'S';
            if (m.live(a.site)) {
                if (a.u1 >= pRespond) {
                    continue;
                }
                // 恶意用户：真的就说没了，假的（或已经消失的）就说还在
                boolean stillThere = bad ? o == null : (o != null) == (a.u2 < accuracy[a.user]);
                if (stillThere) {
                    m.confirm(a.t, a.site, a.user);
                    s.confirms++;
                } else {
                    m.deny(a.t, a.site, a.user);
                    s.denies++;
                }
            } else if (o != null) {
                if (!bad && a.u1 < pReport) {
                    m.report(a.t, a.site, a.user, o.type, a.aiRaw, a.aiCal, true);
                    s.reports++;
                }
            } else if (a.u1 < (k == 'H' ? pFalseH : k == 'C' ? pFalseC : 0)) {
                m.report(a.t, a.site, a.user, "A01", a.aiRawNeg, a.aiCalNeg, false);
                s.reports++;
                s.fakeReports++;
            }
        }
        m.advance(end);
        return s;
    }

    static Method create(String name, Log log) {
        FusionParams d = FusionParams.defaults();
        long seed = (long) param("seed") * 1_000_003L + name.hashCode();
        return switch (name) {
            case "FULL" -> new Full(d, true, 1, true, true, log, seed);
            case "NO_DECAY" -> new Full(d, false, 1, true, true, log, seed);
            case "NO_REP" -> new Full(d, true, 1, false, true, log, seed);
            case "NO_CAL" -> new Full(d, true, 1, true, false, log, seed);
            case "NO_DIV" -> new Full(withGammaKeep(d, 1.0, d.thetaKeep()), true, 1, true, true, log, seed);
            case "NO_HYST" -> new Full(withGammaKeep(d, d.gamma(), d.thetaOn() - 0.001), true, 1, true, true, log, seed);
            case "HL_X0.5" -> new Full(d, true, 0.5, true, true, log, seed);
            case "HL_X2" -> new Full(d, true, 2, true, true, log, seed);
            case "B1", "B2", "B3" -> new Baseline(name.charAt(1) - '0', log);
            default -> throw new IllegalArgumentException("未知方法：" + name);
        };
    }

    static FusionParams withGammaKeep(FusionParams p, double gamma, double thetaKeep) {
        return new FusionParams(p.thetaOn(), thetaKeep, p.thetaOff(), p.wReport(), p.wAi(), p.wConfirm(), p.wDeny(),
                p.maxDelta(), gamma, p.diversityWindow(), p.reviewApproveProb(), p.reviewRejectProb(),
                p.resolvedProb(), p.halfLifeAfterEnd(), p.maxExpectedEnd());
    }

    static Duration seconds(double s) {
        return Duration.ofNanos(Math.round(s * 1e9));
    }

    static double secondsOf(Instant t) {
        return Duration.between(T0, t).toNanos() / 1e9;
    }

    interface Method {
        Stats stats();

        /** 把到期的状态变化（衰减跌破阈值、基线到期、复核）处理到时刻 t。 */
        void advance(double t);

        /** 这个路段上系统里有没有待确认或生效的事件（有才会问路过的人“还在吗”）。 */
        boolean live(int site);

        void report(double t, int site, int user, String type, double aiRaw, double aiCal, boolean truthful);

        void confirm(double t, int site, int user);

        void deny(double t, int site, int user);
    }

    /** 只在“生效”状态变化时写一行。 */
    static final class Log {
        final String method;
        final BufferedWriter w;
        final boolean[] active;

        Log(String method, BufferedWriter w) {
            this.method = method;
            this.w = w;
            this.active = new boolean[sites];
        }

        void set(int site, double t, boolean on) {
            if (active[site] == on) {
                return;
            }
            active[site] = on;
            try {
                w.write(method + "\t" + site + "\t" + String.format("%.1f", t) + "\t" + (on ? 1 : 0) + "\n");
            } catch (IOException e) {
                throw new UncheckedIOException(e);
            }
        }
    }

    /** 虚拟时钟：引擎只从注入的 Clock 取时间（铁律 2），所以能被仿真驱动。 */
    static final class SimClock extends Clock {
        Instant now = T0;

        void set(double t) {
            now = T0.plus(seconds(t));
        }

        @Override
        public ZoneId getZone() {
            return ZoneOffset.UTC;
        }

        @Override
        public Clock withZone(ZoneId zone) {
            return this;
        }

        @Override
        public Instant instant() {
            return now;
        }
    }

    // ------------------------------------------------------------------ 本文方法及其消融

    static final class Full implements Method {
        final Stats stats = new Stats();
        final SimClock clock = new SimClock();
        final FusionEngine engine;
        final boolean decay;
        final double halfLifeScale;
        final boolean useReputation;
        final boolean calibrated;
        final Log log;
        final SplittableRandom rnd;
        final ObstacleEvent[] events = new ObstacleEvent[sites];
        final long[] serial = new long[sites];
        long nextSerial = 1;
        /** [时刻, 路段, 事件序号, 0=状态检查 1=复核] */
        final PriorityQueue<double[]> queue = new PriorityQueue<>(Comparator.comparingDouble(a -> a[0]));
        final Map<Long, ObstacleEvent> toReview = new HashMap<>();
        final Map<Long, Boolean> truthful = new HashMap<>();
        final Reputation[] reputation;
        final double[] reputationAt;

        Full(FusionParams params, boolean decay, double halfLifeScale, boolean useReputation, boolean calibrated,
             Log log, long seed) {
            this.engine = new FusionEngine(params, clock);
            this.decay = decay;
            this.halfLifeScale = halfLifeScale;
            this.useReputation = useReputation;
            this.calibrated = calibrated;
            this.log = log;
            this.rnd = new SplittableRandom(seed);
            this.reputation = new Reputation[kind.length];
            this.reputationAt = new double[kind.length];
            java.util.Arrays.fill(reputation, Reputation.newUser());
        }

        @Override
        public Stats stats() {
            return stats;
        }

        TypeParams type(String code) {
            Double h = HALF_LIFE_H.get(code);
            if (!decay || h == null) {
                return TypeParams.permanent(code);
            }
            return TypeParams.of(code, seconds(h * halfLifeScale * HOUR));
        }

        double reliability(int user, double t) {
            if (!useReputation) {
                return Reputation.newUser().reliability();
            }
            return reputation[user].shrink(seconds(t - reputationAt[user])).reliability();
        }

        @Override
        public void advance(double t) {
            while (!queue.isEmpty() && queue.peek()[0] <= t) {
                double[] a = queue.poll();
                long id = (long) a[2];
                if (a[3] == 1) {
                    clock.set(a[0]);
                    review(id, a[0]);
                    continue;
                }
                int site = (int) a[1];
                ObstacleEvent e = events[site];
                if (serial[site] != id || e == null) {
                    continue; // 事件已经结束
                }
                Instant next = e.nextTransitionAt();
                if (next == null || Math.abs(secondsOf(next) - a[0]) > 1e-6) {
                    continue; // 之后来了新证据，跃迁时刻已经改了（新的时刻另有一条）
                }
                clock.now = next; // 和线上定时任务一样，到点调用 tick
                engine.tick(e);
                settle(site, a[0]);
                if (events[site] != null && !next.equals(e.nextTransitionAt())) {
                    schedule(site);
                }
            }
            clock.set(t);
        }

        void settle(int site, double t) {
            ObstacleEvent e = events[site];
            log.set(site, t, e.status() == EventStatus.ACTIVE);
            if (!e.status().isLive()) {
                events[site] = null;
            }
        }

        void schedule(int site) {
            Instant next = events[site].nextTransitionAt();
            if (next != null) {
                queue.add(new double[] {secondsOf(next), site, serial[site], 0});
            }
        }

        void apply(int site, double t, Evidence x) {
            engine.apply(events[site], x);
            settle(site, t);
            if (events[site] != null) {
                schedule(site);
            }
        }

        /** 复核只回写信誉（§6.2.5）：事件第一条上报属实，上报人 α+1、否认人 β+1；不属实，上报人 β+2。 */
        void review(long id, double t) {
            ObstacleEvent e = toReview.remove(id);
            boolean real = truthful.remove(id);
            stats.reviews++;
            if (!useReputation) {
                return;
            }
            for (EvidenceRecord r : e.evidence()) {
                int u = r.userId() == null ? -1 : r.userId().intValue();
                if (u < 0 || (r.kind() != EvidenceKind.REPORT && r.kind() != EvidenceKind.DENY)) {
                    continue;
                }
                Reputation now = reputation[u].shrink(seconds(t - reputationAt[u]));
                if (r.kind() == EvidenceKind.REPORT) {
                    reputation[u] = real ? now.reportConfirmed() : now.reportRejected();
                } else if (real) {
                    reputation[u] = now.denialRefuted();
                } else {
                    continue;
                }
                reputationAt[u] = t;
            }
        }

        @Override
        public boolean live(int site) {
            return events[site] != null;
        }

        @Override
        public void report(double t, int site, int user, String type, double aiRaw, double aiCal, boolean real) {
            ObstacleEvent e = events[site];
            if (e == null) {
                e = engine.newEvent(type(type));
                events[site] = e;
                serial[site] = nextSerial++;
                stats.events++;
                if (rnd.nextDouble() < param("review_share")) {
                    double delay = param("review_delay_min_h")
                            + rnd.nextDouble() * (param("review_delay_max_h") - param("review_delay_min_h"));
                    queue.add(new double[] {t + delay * HOUR, site, serial[site], 1});
                    toReview.put(serial[site], e);
                    truthful.put(serial[site], real);
                }
            }
            apply(site, t, Evidence.report(user, reliability(user, t), calibrated ? aiCal : aiRaw));
        }

        @Override
        public void confirm(double t, int site, int user) {
            apply(site, t, Evidence.confirm(user, reliability(user, t)));
        }

        @Override
        public void deny(double t, int site, int user) {
            apply(site, t, Evidence.deny(user, reliability(user, t)));
        }
    }

    // ------------------------------------------------------------------ 基线

    /**
     * B1 计数阈值：最近 TTL 内 ≥ k 个不同的人上报或确认就生效；B2 多数投票：最近 TTL 内上报和确认多于否认就生效；
     * B3 只看 AI：最近 TTL 内有一条上报的 AI 自报概率（不校准）≥ θ 就生效，相当于“模型说有障碍就算”：
     * 校准后的 a 去掉了校准集的基准率，是给融合当似然比用的，不能直接拿阈值判断（千问校准后最高只有 0.62）。
     * 都不看信誉，到期即失效（固定存活时间）。
     */
    static final class Baseline implements Method {
        final Stats stats = new Stats();
        final int variant;
        final double ttl = param("baseline_ttl_h") * HOUR;
        final int k = (int) param("b1_k");
        final double theta = param("b3_theta");
        final Log log;
        /** 每个路段最近 TTL 内的投票：[时刻, 1 上报 / 2 确认 / 3 否认, AI 概率, 用户] */
        final ArrayDeque<double[]>[] votes;
        final PriorityQueue<double[]> queue = new PriorityQueue<>(Comparator.comparingDouble(a -> a[0]));
        double now;

        @SuppressWarnings("unchecked")
        Baseline(int variant, Log log) {
            this.variant = variant;
            this.log = log;
            this.votes = new ArrayDeque[sites];
            for (int s = 0; s < sites; s++) {
                votes[s] = new ArrayDeque<>();
            }
        }

        @Override
        public Stats stats() {
            return stats;
        }

        @Override
        public void advance(double t) {
            while (!queue.isEmpty() && queue.peek()[0] <= t) {
                double[] a = queue.poll();
                now = a[0];
                log.set((int) a[1], now, active((int) a[1]));
            }
            now = t;
        }

        void prune(int site) {
            while (!votes[site].isEmpty() && votes[site].peekFirst()[0] <= now - ttl) {
                votes[site].pollFirst();
            }
        }

        boolean active(int site) {
            prune(site);
            int pos = 0;
            int neg = 0;
            boolean ai = false;
            Set<Integer> people = new HashSet<>();
            for (double[] v : votes[site]) {
                if (v[1] == 3) {
                    neg++;
                } else {
                    pos++;
                    people.add((int) v[3]);
                    ai |= v[1] == 1 && v[2] >= theta;
                }
            }
            return switch (variant) {
                case 1 -> people.size() >= k;
                case 2 -> pos > neg;
                default -> ai;
            };
        }

        @Override
        public boolean live(int site) {
            prune(site);
            for (double[] v : votes[site]) {
                if (v[1] == 1 || (variant != 3 && v[1] == 2)) {
                    return true;
                }
            }
            return false;
        }

        void vote(double t, int site, int what, double ai, int user) {
            now = t;
            votes[site].addLast(new double[] {t, what, ai, user});
            queue.add(new double[] {t + ttl + 0.1, site});
            log.set(site, t, active(site));
        }

        @Override
        public void report(double t, int site, int user, String type, double aiRaw, double aiCal, boolean real) {
            if (!live(site)) {
                stats.events++;
            }
            vote(t, site, 1, aiRaw, user);
        }

        @Override
        public void confirm(double t, int site, int user) {
            vote(t, site, 2, 0, user);
        }

        @Override
        public void deny(double t, int site, int user) {
            vote(t, site, 3, 0, user);
        }
    }
}
