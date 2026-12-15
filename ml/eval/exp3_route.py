"""实验三（规划 §6.3 的评测；SRS KPI-07、KPI-08）：画像路线可行率与规划延迟。

20 组起终点 × 6 种画像 × 3 档障碍，逐个请求后端的 /routes/plan，记下时延，再用本脚本独立实现的“对画像不可通行”
规则（SRS 3.18 节）核对结果：
- 起终点：校园片区 15 组（路网节点两两配对，直线距离 200–800 米）；花庄站片区 5 组（起点离站厅 150 米以上，
  终点为花庄站，按画像推荐出入口）。节点按固定随机种子抽取，请求里直接给节点坐标（WGS84），吸附没有歧义。
- 障碍：L0 只有路网自带的人工封闭（花庄站 A 口直梯暂停使用，来自公开信息），没有障碍事件；L1 每个片区随机加障碍
  （校园 10 个、花庄站 4 个）；L2 再加一批（校园 10 个、花庄站 3 个），另把花庄站 C 口直梯报为停用（D01）——
  两部直梯都不能用，轮椅就进不了站，用来检验“走不通时说明原因”。随机障碍落在随机一条边的中点，类型一半取对某些画像
  阻断的 B01/B04/B05/C02/D01，一半取其余影响路由的类型，严重度取类型的默认值。
- 障碍都通过真实接口造：public1 上报（照片是纯色示意图，测试后端用模拟 AI），reviewer 复核通过，事件生效。
- 核对：画像路线逐条边按行进方向检查——台阶、逆行扶梯、轮椅和婴儿车上扶梯、净宽 < 0.9 米、路缘高差 > 3 厘米、
  坡度超过轮椅的上限、人工封闭、生效的阻断类事件，碰到任何一条就记为违规；接口说走不通时，用同样的规则在路网上做
  广度优先搜索，确实到不了才算对。可行率 = 判对的请求 / 全部请求（KPI-07 的口径）。
- 时延：单个客户端顺序请求、本机回环，不是 k6 压测，活事件数也远少于 NFR-02 的压测条件（1000 个），只作参考。

路网、事件吸附到的边从测试库只读查询（docker compose exec psql）。结果写到 ml/reports/exp3/：requests.jsonl（每个请求
一行，不含坐标）、summary.json、summary.md。

在仓库根目录运行（本机 conda 的 test 环境，需要 requests、numpy）。先重建测试库（见 AGENTS.md），再用预览配置
backend-testdb 启动测试后端（18090），然后：
    python -I -X utf8 ml/eval/exp3_route.py
脚本会往测试库里写上报、事件和复核记录；只接受 18090 端口的测试后端，测试库里已有事件时拒绝运行。
"""

from __future__ import annotations

import argparse
import csv
import io
import json
import random
import re
import subprocess
import time
import uuid
from collections import Counter, defaultdict, deque
from pathlib import Path

import numpy as np
import requests
from PIL import Image, ImageDraw

REPO = Path(__file__).resolve().parents[2]
FIXTURE = REPO / "backend/inchway-server/src/test/java/com/inchway/server/support/AbstractDbTest.java"
TAXONOMY = REPO / "data/taxonomy/obstacle-types.json"
PROFILES = ("WC_M", "WC_E", "STR", "LUG", "VI", "ELD")
PROFILE_NAMES = {"WC_M": "手动轮椅", "WC_E": "电动轮椅", "STR": "婴儿车", "LUG": "拉杆箱", "VI": "视障", "ELD": "老年"}
BLOCKERS = ("B01", "B04", "B05", "C02", "D01")
STATION = "花庄站"
SEED = 20261212
VERTICAL = ("STAIRS", "ELEVATOR", "ESCALATOR")


# ---------- 测试库只读查询 ----------


def sql(query: str) -> list[dict]:
    cmd = [
        "docker",
        "compose",
        "-f",
        "deploy/docker-compose.yml",
        "--env-file",
        "deploy/.env",
        "exec",
        "-T",
        "postgres",
        "sh",
        "-c",
        'psql -X -q -U "$POSTGRES_USER" -d inchway_test --csv',
    ]
    out = subprocess.run(cmd, input=query, capture_output=True, text=True, encoding="utf-8", check=True, cwd=REPO)
    return list(csv.DictReader(io.StringIO(out.stdout)))


def num(v: str) -> float | None:
    return None if v in ("", None) else float(v)


def load_network() -> tuple[dict[int, dict], dict[int, dict], set[tuple[int, str]], list[int]]:
    nodes = {
        int(r["id"]): {"type": r["node_type"], "zone": r["zone"], "lng": float(r["lng"]), "lat": float(r["lat"])}
        for r in sql("SELECT id, node_type, zone, ST_X(geom) AS lng, ST_Y(geom) AS lat FROM ped_node;")
    }
    edges = {}
    for r in sql("""SELECT id, source, target, edge_type, zone, length_m, slope_pct, width_m, kerb_height_cm,
                           ST_X(ST_LineInterpolatePoint(geom, 0.5)) AS mlng,
                           ST_Y(ST_LineInterpolatePoint(geom, 0.5)) AS mlat
                    FROM ped_edge;"""):
        edges[int(r["id"])] = {
            "id": int(r["id"]),
            "source": int(r["source"]),
            "target": int(r["target"]),
            "type": r["edge_type"],
            "zone": r["zone"],
            "length": float(r["length_m"]),
            "slope": num(r["slope_pct"]),
            "width": num(r["width_m"]),
            "kerb": num(r["kerb_height_cm"]),
            "mid": (float(r["mlng"]), float(r["mlat"])),
        }
    closures = {
        (int(r["edge_id"]), r["profile"]) for r in sql("SELECT edge_id, profile FROM edge_penalty WHERE blocked;")
    }
    halls = [
        int(r["id"])
        for r in sql(f"""
        SELECT DISTINCT h.id FROM metro_entrance me
        JOIN ped_edge e ON e.source = me.node_id OR e.target = me.node_id
        JOIN ped_node h ON h.id IN (e.source, e.target) AND h.node_type = 'STATION_HALL'
        WHERE me.station_name = '{STATION}';""")
    ]
    return nodes, edges, closures, halls


def live_events() -> list[dict]:
    """生效和疑似的事件，带吸附到的边和类型的画像影响。"""
    return [
        {
            "id": int(r["id"]),
            "status": r["status"],
            "type": r["type_code"],
            "edge": int(r["edge_id"]) if r["edge_id"] else None,
            "effect": json.loads(r["profile_effect"]),
            "routing": r["affects_routing"] == "t",
        }
        for r in sql("""SELECT o.id, o.status, o.type_code, o.edge_id, t.profile_effect, t.affects_routing
                            FROM obstacle_event o JOIN obstacle_type t ON t.code = o.type_code
                            WHERE o.status IN ('PENDING', 'ACTIVE') ORDER BY o.id;""")
    ]


def blocking_edges(events: list[dict]) -> dict[str, set[int]]:
    out: dict[str, set[int]] = defaultdict(set)
    for e in events:
        if e["status"] == "ACTIVE" and e["edge"] is not None and e["routing"]:
            for p in PROFILES:
                if e["effect"].get(p) == "BLOCK":
                    out[p].add(e["edge"])
    return out


# ---------- 不可通行规则（SRS 3.18 节，独立实现，不调用数据库函数） ----------


def why_blocked(e: dict, profile: str, direction: int, blocked: dict[str, set[int]], closures: set) -> str | None:
    """沿 direction（1 顺着边的几何方向，-1 逆着）走这条边对画像是否不可通行；返回原因，可通行时返回 None。"""
    wc = profile in ("WC_M", "WC_E")
    if (e["id"], profile) in closures:
        return "人工封闭"
    if e["id"] in blocked.get(profile, ()):
        return "生效的阻断障碍"
    if e["type"] == "STAIRS" and wc:
        return "台阶"
    if e["type"] == "ESCALATOR" and (direction < 0 or wc or profile == "STR"):
        return "扶梯"
    if wc and e["width"] is not None and e["width"] < 0.9:
        return "净宽不足"
    if wc and e["kerb"] is not None and e["kerb"] > 3:
        return "路缘高差"
    if e["type"] not in VERTICAL:
        s = (e["slope"] or 0) * direction
        if (profile == "WC_M" and abs(s) > 12.5) or (profile == "WC_E" and abs(s) > 16.67):
            return "坡度"
    return None


def reachable(edges: dict[int, dict], profile: str, start: int, targets: set[int], blocked, closures) -> bool:
    adj: dict[int, list[int]] = defaultdict(list)
    for e in edges.values():
        if why_blocked(e, profile, 1, blocked, closures) is None:
            adj[e["source"]].append(e["target"])
        if why_blocked(e, profile, -1, blocked, closures) is None:
            adj[e["target"]].append(e["source"])
    seen, queue = {start}, deque([start])
    while queue:
        n = queue.popleft()
        if n in targets:
            return True
        for m in adj[n]:
            if m not in seen:
                seen.add(m)
                queue.append(m)
    return False


def check_route(route: dict, edges, profile: str, start: int, targets: set[int], blocked, closures) -> list[str]:
    """沿接口给的逐段说明走一遍：边要首尾相接，从起点到终点，每条边按行进方向都可通行。"""
    problems, cur = [], start
    for seg in route["segments"]:
        e = edges.get(seg["edgeId"])
        if e is None:
            problems.append(f"边 {seg['edgeId']} 不在路网里")
            return problems
        if e["source"] == cur:
            direction, nxt = 1, e["target"]
        elif e["target"] == cur:
            direction, nxt = -1, e["source"]
        else:
            problems.append(f"边 {e['id']} 和上一段不相接")
            return problems
        reason = why_blocked(e, profile, direction, blocked, closures)
        if reason:
            problems.append(f"边 {e['id']}（{e['type']}）：{reason}")
        cur = nxt
    if cur not in targets:
        problems.append("没有走到终点")
    return problems


# ---------- 接口 ----------


class Api:
    def __init__(self, base: str) -> None:
        self.root = base.rstrip("/") + "/api/v1"
        self.http = requests.Session()

    def call(self, method: str, path: str, token: str | None = None, **kw) -> tuple[int, dict | None]:
        headers = kw.pop("headers", {})
        if token:
            headers["Authorization"] = f"Bearer {token}"
        r = self.http.request(method, self.root + path, headers=headers, timeout=60, **kw)
        try:
            return r.status_code, r.json()
        except ValueError:
            return r.status_code, None

    def must(self, method: str, path: str, token: str | None = None, **kw) -> dict:
        status, body = self.call(method, path, token, **kw)
        if status != 200 or not body or body.get("code") != "00000":
            raise SystemExit(f"{method} {path} 失败：{status} {(body or {}).get('code')} {(body or {}).get('message')}")
        return body.get("data")


def fixture_password() -> str:
    m = re.search(r'DEMO_PASSWORD = "([^"]+)"', FIXTURE.read_text(encoding="utf-8"))
    if not m:
        raise SystemExit("测试夹具里没找到 DEMO_PASSWORD")
    return m.group(1)


def photo() -> bytes:
    im = Image.new("RGB", (480, 360), (190, 190, 186))
    ImageDraw.Draw(im).rectangle([150, 90, 330, 270], fill=(200, 120, 40))
    buf = io.BytesIO()
    im.save(buf, "PNG")
    return buf.getvalue()


def login(api: Api, username: str, password: str) -> str:
    for _ in range(15):  # 后端刚启动时演示账号还没建好
        status, body = api.call("POST", "/auth/login", json={"username": username, "password": password})
        if status == 200 and body and body.get("code") == "00000":
            return body["data"]["token"]
        time.sleep(2)
    raise SystemExit(f"{username} 登录失败")


def report(api: Api, token: str, lng: float, lat: float, type_code: str, severity: int, png: bytes) -> int:
    draft = api.must(
        "POST",
        "/reports/drafts",
        token,
        files={"photo": ("photo.png", png, "image/png")},
        params={"lng": lng, "lat": lat, "crs": "WGS84", "accuracy": 6},
        headers={"Idempotency-Key": str(uuid.uuid4())},
    )
    for _ in range(50):
        if api.must("GET", f"/reports/{draft['id']}", token, params={"crs": "WGS84"})["status"] != "AI_PENDING":
            break
        time.sleep(0.3)
    api.must("POST", f"/reports/{draft['id']}/submit", token, json={"typeCode": type_code, "severity": severity})
    return draft["id"]


def approve_all(api: Api, token: str) -> int:
    """复核队列里的任务全部通过；返回通过的条数。"""
    n = 0
    for _ in range(10):
        tasks = api.must("GET", "/admin/review-tasks", token, params={"page": 1, "size": 100})["records"]
        done = 0
        for t in tasks:
            status, body = api.call(
                "POST", f"/admin/review-tasks/{t['id']}/decision", token, json={"decision": "APPROVE"}
            )
            done += status == 200 and bool(body) and body.get("code") == "00000"
        n += done
        if not done:
            break
    return n


# ---------- 实验 ----------


def dist_m(a: dict, b: dict) -> float:
    dx = (a["lng"] - b["lng"]) * 111320 * np.cos(np.radians((a["lat"] + b["lat"]) / 2))
    dy = (a["lat"] - b["lat"]) * 111320
    return float(np.hypot(dx, dy))


def pick_ods(rng: random.Random, nodes, edges, halls) -> list[dict]:
    degree = Counter()
    for e in edges.values():
        degree[e["source"]] += 1
        degree[e["target"]] += 1

    def ground(zone: str) -> list[int]:
        """片区里连着边的普通路口，按编号排序（抽样可重复）。"""
        return sorted(n for n, v in nodes.items() if v["zone"] == zone and v["type"] == "JUNCTION" and degree[n])

    ods, campus = [], ground("CAMPUS")
    while len(ods) < 15:
        a, b = rng.sample(campus, 2)
        if 200 <= dist_m(nodes[a], nodes[b]) <= 800 and all({a, b} != {o["from"], o["to"]} for o in ods):
            ods.append(
                {
                    "od": f"C{len(ods) + 1:02d}",
                    "zone": "CAMPUS",
                    "from": a,
                    "to": b,
                    "straight_m": round(dist_m(nodes[a], nodes[b])),
                }
            )
    hall = nodes[halls[0]]
    starts = [n for n in ground("HUAZHUANG") if dist_m(nodes[n], hall) >= 150]
    for i, a in enumerate(rng.sample(starts, 5)):
        ods.append(
            {
                "od": f"H{i + 1:02d}",
                "zone": "HUAZHUANG",
                "from": a,
                "to": None,
                "straight_m": round(dist_m(nodes[a], hall)),
            }
        )
    return ods


def random_obstacles(rng: random.Random, edges, zone: str, k: int, taxonomy: dict) -> list[tuple[dict, str]]:
    others = [t["code"] for t in taxonomy["types"] if t["affectsRouting"] and t["code"] not in BLOCKERS]
    pool = sorted((e for e in edges.values() if e["zone"] == zone and e["type"] not in VERTICAL), key=lambda e: e["id"])
    return [(e, rng.choice(BLOCKERS) if rng.random() < 0.5 else rng.choice(others)) for e in rng.sample(pool, k)]


def plan(api: Api, token: str, nodes, od: dict, profile: str) -> tuple[float, int, dict | None]:
    body = {
        "from": {"lng": nodes[od["from"]]["lng"], "lat": nodes[od["from"]]["lat"]},
        "profile": profile,
        "crs": "WGS84",
        "compare": True,
    }
    if od["to"] is None:
        body["stationName"] = STATION
    else:
        body["to"] = {"lng": nodes[od["to"]]["lng"], "lat": nodes[od["to"]]["lat"]}
    t0 = time.perf_counter()
    status, resp = api.call("POST", "/routes/plan", token, json=body)
    return (time.perf_counter() - t0) * 1000, status, (resp or {}).get("data")


def pct(values: list[float], q: float) -> float | None:
    return round(float(np.percentile(values, q)), 1) if values else None


def summarize(rows: list[dict]) -> dict:
    out: dict = {"by_level": {}, "by_profile": {}, "latency_ms": {}}
    for level in sorted({r["level"] for r in rows}):
        rs = [r for r in rows if r["level"] == level]
        out["by_level"][level] = {
            "requests": len(rs),
            "routed": sum(r["routed"] for r in rs),
            "no_route": sum(not r["routed"] for r in rs),
            "no_route_confirmed": sum(not r["routed"] and r["correct"] for r in rs),
            "violations": sum(len(r["problems"]) for r in rs),
            "correct": sum(r["correct"] for r in rs),
            "feasibility": round(sum(r["correct"] for r in rs) / len(rs), 4),
            "live_events": rs[0]["live_events"],
            "blocking_events": rs[0]["blocking_events"],
        }
    for p in PROFILES:
        rs = [r for r in rows if r["profile"] == p]
        ratios = [r["detour_ratio"] for r in rs if r["detour_ratio"] is not None]
        out["by_profile"][p] = {
            "requests": len(rs),
            "routed": sum(r["routed"] for r in rs),
            "no_route": sum(not r["routed"] for r in rs),
            "detour_median": round(float(np.median(ratios)), 3) if ratios else None,
            "detour_max": round(max(ratios), 3) if ratios else None,
            "detour_over_1": sum(x > 1.0001 for x in ratios),
            "avoided_events": sum(r["avoided"] for r in rs),
            "station_choices": dict(Counter(r["station_choice"] for r in rs if r["station_choice"])),
        }
    groups = {
        "全部": rows,
        "终点为一个点": [r for r in rows if r["zone"] == "CAMPUS"],
        "终点为地铁站": [r for r in rows if r["zone"] == "HUAZHUANG"],
    }
    groups.update({f"档 {lv}": [r for r in rows if r["level"] == lv] for lv in sorted({r["level"] for r in rows})})
    for name, rs in groups.items():
        ms = [r["latency_ms"] for r in rs]
        out["latency_ms"][name] = {"n": len(ms), "p50": pct(ms, 50), "p95": pct(ms, 95), "max": round(max(ms), 1)}
    out["requests"] = len(rows)
    out["correct"] = sum(r["correct"] for r in rows)
    out["feasibility"] = round(out["correct"] / len(rows), 4)
    return out


def summary_md(s: dict, meta: dict) -> str:
    lines = [
        f"实验三结果（{meta['finished']}，种子 {meta['seed']}；20 组起终点 × 6 种画像 × 3 档障碍）",
        "",
        f"可行率：{s['correct']} / {s['requests']} = {s['feasibility']:.1%}",
        "",
        "| 障碍档 | 活事件（生效的阻断类） | 请求 | 有路线 | 走不通（核实确实到不了） | 违规的边 | 判对 |",
        "|---|---|---|---|---|---|---|",
    ]
    for lv, v in s["by_level"].items():
        lines.append(
            f"| {lv} | {v['live_events']}（{v['blocking_events']}） | {v['requests']} | {v['routed']} "
            f"| {v['no_route']}（{v['no_route_confirmed']}） | {v['violations']} | {v['correct']} |"
        )
    lines += [
        "",
        "| 画像 | 有路线 / 请求 | 绕行比中位数 / 最大 | 比最短路长的 | 避开的障碍（次） | 推荐的出入口 |",
        "|---|---|---|---|---|---|",
    ]
    for p, v in s["by_profile"].items():
        ch = "、".join(f"{k} 口 {n}" for k, n in sorted(v["station_choices"].items())) or "—"
        lines.append(
            f"| {PROFILE_NAMES[p]} | {v['routed']} / {v['requests']} | {v['detour_median']} / {v['detour_max']} "
            f"| {v['detour_over_1']} | {v['avoided_events']} | {ch} |"
        )
    lines += ["", "| 请求 | 个数 | P50（毫秒） | P95 | 最大 |", "|---|---|---|---|---|"]
    for name, v in s["latency_ms"].items():
        lines.append(f"| {name} | {v['n']} | {v['p50']} | {v['p95']} | {v['max']} |")
    return "\n".join(lines) + "\n"


def main() -> None:
    ap = argparse.ArgumentParser(description=__doc__, formatter_class=argparse.RawDescriptionHelpFormatter)
    ap.add_argument("--base", default="http://localhost:18090")
    ap.add_argument("--out", default=str(REPO / "ml" / "reports" / "exp3"))
    ap.add_argument("--seed", type=int, default=SEED)
    args = ap.parse_args()
    if not args.base.rstrip("/").endswith(":18090"):
        raise SystemExit("只对测试后端（18090，测试库）运行：脚本会写入上报和事件")
    if live_events():
        raise SystemExit("测试库里已有障碍事件：先重建测试库（见 AGENTS.md）再运行")

    rng = random.Random(args.seed)
    taxonomy = json.loads(TAXONOMY.read_text(encoding="utf-8"))
    severity = {t["code"]: t["defaultSeverity"] for t in taxonomy["types"]}
    nodes, edges, closures, halls = load_network()
    if not halls:
        raise SystemExit(f"路网里没有{STATION}的站厅")
    ods = pick_ods(rng, nodes, edges, halls)
    plan_l1 = random_obstacles(rng, edges, "CAMPUS", 10, taxonomy) + random_obstacles(
        rng, edges, "HUAZHUANG", 4, taxonomy
    )
    plan_l2 = random_obstacles(rng, edges, "CAMPUS", 10, taxonomy) + random_obstacles(
        rng, edges, "HUAZHUANG", 3, taxonomy
    )
    lifts = [
        e
        for e in edges.values()
        if e["zone"] == "HUAZHUANG" and e["type"] == "ELEVATOR" and not any((e["id"], p) in closures for p in PROFILES)
    ]
    if len(lifts) != 1:
        raise SystemExit(f"预期花庄站只有 1 部能用的直梯，实际 {len(lifts)} 部：路网数据变了，先核对再改脚本")
    plan_l2.append((lifts[0], "D01"))

    api = Api(args.base)
    password = fixture_password()
    tok_public, tok_reviewer = login(api, "public1", password), login(api, "reviewer", password)
    api.must("PUT", "/me/consents/PROFILE", tok_public, json={"policyVersion": "v1"})
    png = photo()
    out = Path(args.out)
    out.mkdir(parents=True, exist_ok=True)
    rows: list[dict] = []

    # 预热：JIT 和数据库缓存，不计入结果
    for od in ods[:2]:
        for p in PROFILES:
            plan(api, tok_public, nodes, od, p)

    for level, adds in (("L0", []), ("L1", plan_l1), ("L2", plan_l2)):
        for e, code in adds:
            report(api, tok_public, e["mid"][0], e["mid"][1], code, severity[code], png)
        approved = approve_all(api, tok_reviewer)
        time.sleep(3)
        events = live_events()
        blocked = blocking_edges(events)
        n_block = sum(1 for e in events if e["status"] == "ACTIVE" and e["routing"] and "BLOCK" in e["effect"].values())
        print(
            f"{level}：新上报 {len(adds)} 条，复核通过 {approved} 条；活事件 {len(events)} 个"
            f"（生效 {sum(e['status'] == 'ACTIVE' for e in events)}，其中阻断类 {n_block}）"
        )
        for od in ods:
            targets = set(halls) if od["to"] is None else {od["to"]}
            for p in PROFILES:
                ms, status, data = plan(api, tok_public, nodes, od, p)
                if status != 200 or data is None:
                    raise SystemExit(f"{od['od']} {p} 规划失败：HTTP {status}")
                route, shortest = data.get("route"), data.get("shortest")
                problems = check_route(route, edges, p, od["from"], targets, blocked, closures) if route else []
                can_reach = reachable(edges, p, od["from"], targets, blocked, closures)
                reason = data.get("unreachableReason")
                correct = (not problems) if route else (not can_reach and bool(reason))
                rows.append(
                    {
                        "level": level,
                        "od": od["od"],
                        "zone": od["zone"],
                        "straight_m": od["straight_m"],
                        "profile": p,
                        "latency_ms": round(ms, 1),
                        "routed": route is not None,
                        "problems": problems,
                        "reachable_by_check": can_reach,
                        "correct": correct,
                        "length_m": round(route["lengthM"], 1) if route else None,
                        "shortest_m": round(shortest["lengthM"], 1) if shortest else None,
                        "detour_ratio": round(route["lengthM"] / shortest["lengthM"], 4)
                        if route and shortest and shortest["lengthM"] > 0
                        else None,
                        "avoided": len(data.get("avoidedEvents") or []),
                        "station_choice": (data.get("station") or {}).get("chosenCode"),
                        "unreachable_reason": reason,
                        "live_events": len(events),
                        "blocking_events": n_block,
                    }
                )
        bad = [r for r in rows if r["level"] == level and not r["correct"]]
        print(f"  {len(ods) * len(PROFILES)} 个请求，判错 {len(bad)} 个")
        for r in bad[:10]:
            print(f"    {r['od']} {r['profile']}：{'；'.join(r['problems']) or '接口说走不通，但按规则能到'}")

    # 不写坐标：结果里只有节点编号、距离和接口给的文字
    if any(re.search(r"\d{2,3}\.\d{4,}", r["unreachable_reason"] or "") for r in rows):
        raise SystemExit("走不通的原因里像是有坐标，先看一下再写文件")
    with open(out / "requests.jsonl", "w", encoding="utf-8", newline="\n") as f:
        for r in rows:
            f.write(json.dumps(r, ensure_ascii=False) + "\n")
    s = summarize(rows)
    meta = {
        "finished": time.strftime("%Y-%m-%d %H:%M"),
        "seed": args.seed,
        "base": args.base,
        "ods": [{k: v for k, v in od.items() if k in ("od", "zone", "straight_m")} for od in ods],
    }
    (out / "summary.json").write_text(
        json.dumps({"meta": meta, **s}, ensure_ascii=False, indent=2) + "\n", encoding="utf-8", newline="\n"
    )
    md = summary_md(s, meta)
    (out / "summary.md").write_text(md, encoding="utf-8", newline="\n")
    print(md)


if __name__ == "__main__":
    main()
