"""生成报告附录 B 的功能待办表和附录 E 的障碍分类表。

- 功能待办：模块和待办项名称取自《可行性分析报告》附录 A.1，状态取自《软件需求规格说明书》第 3.4 节的
  功能需求表（以 SRS 为准，SRS 改了状态重新运行即可）。
- 障碍分类表：取自 `data/taxonomy/obstacle-types.json`（和数据库种子 V3 一致）。

生成的内容写进 13-附录.md 里 `<!-- gen:名字 -->` 和 `<!-- /gen -->` 之间。在仓库根目录运行：
    python -X utf8 docs/report/tools/appendix_tables.py
"""

from __future__ import annotations

import json
import re
import sys
from pathlib import Path

sys.path.insert(0, str(Path(__file__).resolve().parent))  # 用同目录的 test_tables.fill（python -I 时也能找到）
from test_tables import fill  # noqa: E402

REPO = Path(__file__).resolve().parents[3]
SRS = REPO / "docs" / "02-软件需求规格说明书.md"
FEASIBILITY = REPO / "docs" / "01-可行性分析报告.md"
TAXONOMY = REPO / "data" / "taxonomy" / "obstacle-types.json"
APPENDIX = REPO / "docs" / "report" / "13-附录.md"
STATUS_WORDS = ("已实现", "部分", "未实现")
# SRS v1.0 评审后新增、可行性分析报告附录 A.1 里没有的需求：（模块, 待办项）
EXTRA = {"FR-H11": ("M11", "登录与设置"), "FR-H12": ("M11", "紧急联系人与一键拨号")}


def cells(line: str) -> list[str]:
    return [c.strip() for c in line.strip().strip("|").split(" | ")]


def srs_requirements() -> dict[str, dict]:
    reqs, in_table = {}, False
    for line in SRS.read_text(encoding="utf-8").splitlines():
        if line.startswith("| 编号 | 需求（系统应……） | 优先级 | 验收标准 | 状态 |"):
            in_table = True
        elif not line.startswith("|"):
            in_table = False
        elif in_table and line.startswith("| FR-"):
            c = cells(line)
            rid = c[0].replace("★", "").strip()
            status = c[4]
            word = next((w for w in STATUS_WORDS if status.startswith(w)), None)
            if word is None:
                raise SystemExit(f"SRS 里 {rid} 的状态认不出：{status[:40]}")
            reqs[rid] = {"star": "★" in c[0], "priority": c[2], "status": status, "word": word}
    return reqs


def backlog_items() -> list[dict]:
    items = []
    for line in FEASIBILITY.read_text(encoding="utf-8").splitlines():
        if re.match(r"^\| M\d\d \| FR-", line):
            c = cells(line)
            items.append({"module": c[0], "id": c[1].replace("★", "").strip(), "name": c[2]})
    for rid, (module, name) in EXTRA.items():
        if all(i["id"] != rid for i in items):
            last = max(k for k, i in enumerate(items) if i["module"] <= module)
            items.insert(last + 1, {"module": module, "id": rid, "name": name})
    return items


def short(text: str, limit: int = 70) -> str:
    text = re.sub(r"`([^`]*)`", r"\1", text)
    return text if len(text) <= limit else text[: limit - 1] + "…"


def backlog_table() -> str:
    reqs, items = srs_requirements(), backlog_items()
    listed = {i["id"] for i in items}
    missing = sorted(set(reqs) - listed)
    if missing:
        raise SystemExit(f"可行性分析报告附录 A.1 里没有这些需求的模块：{missing}")
    stray = sorted(listed - set(reqs))
    if stray:
        raise SystemExit(f"附录 A.1 里有 SRS 没有的需求：{stray}")
    rows = ["| 模块 | 编号 | 待办项 | 优先级 | 状态 |", "|---|---|---|---|---|"]
    for it in items:
        r = reqs[it["id"]]
        rid = it["id"] + (" ★" if r["star"] else "")
        rows.append(f"| {it['module']} | {rid} | {it['name']} | {r['priority']} | {short(r['status'])} |")
    count = {w: sum(1 for r in reqs.values() if r["word"] == w) for w in STATUS_WORDS}
    head = (
        f"共 {len(reqs)} 条：已实现 {count['已实现']}、部分实现 {count['部分']}、未实现 {count['未实现']}。"
        "状态取自需求规格说明书第 3.4 节（按代码基线核对），“H5”表示只在 H5 上验证过。\n\n"
        "表 B-1 功能待办\n\n"
    )
    return head + "\n".join(rows)


def effect(v: object) -> str:
    if v == "BLOCK":
        return "阻断"
    if v == "SLOPE_RULE":
        return "按坡度"
    return f"×{v}"


def taxonomy_table() -> str:
    t = json.loads(TAXONOMY.read_text(encoding="utf-8"))
    cats = {c["code"]: c["name"] for c in t["categories"]}
    profiles = t["profiles"]
    head = "| 编码 | 大类 | 名称 | 例子 | 默认严重度 | 半衰期 | " + " | ".join(p["name"] for p in profiles) + " |"
    rows = ["表 E-1 障碍分类表", "", head, "|" + "---|" * (6 + len(profiles))]
    for ty in t["types"]:
        hl = ty["halfLifeHours"]
        life = "不衰减" if hl is None else (f"{hl // 24} 天" if hl >= 24 and hl % 24 == 0 else f"{hl} 小时")
        eff = " | ".join(effect(ty["effects"][p["code"]]) for p in profiles)
        rows.append(
            f"| {ty['code']} | {cats[ty['category']]} | {ty['name']} | {ty['example']} | {ty['defaultSeverity']} "
            f"| {life} | {eff} |"
        )
    return "\n".join(rows)


def main() -> None:
    fill(APPENDIX, {"backlog": backlog_table(), "taxonomy": taxonomy_table()})
    print(f"已更新 {APPENDIX.name}：功能待办、障碍分类表")


if __name__ == "__main__":
    main()
