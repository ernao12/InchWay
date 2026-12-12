"""重新生成《软件测试说明》（09）第 5 章的需求追踪表，并打印该章开头几句话要用的统计。

- 需求的列表和顺序沿用表里现有的行（SRS 的全部 95 条需求编号）；
- 实现状态取自《软件需求规格说明书》第 5 章需求追踪矩阵的“状态”列，矩阵里没有的（KPI、AC）保持原样；
- 用例取自 09 第 4 章各用例的“追踪”一列，执行情况取自《软件测试报告》（10），同一用例以后出现的为准；
- 说明列：用例全部执行过的留空，执行了一部分的写“n 个还没执行”，一个都没执行的保留原来的说明；
  结果为“部分”的用例单独列出（“已执行”一列把它们算作执行过）。

生成的表写进 09 里 `<!-- gen:trace -->` 和 `<!-- /gen -->` 之间。在仓库根目录运行：
    python -X utf8 docs/report/tools/trace_table.py
"""

from __future__ import annotations

import re
import sys
from pathlib import Path

sys.path.insert(0, str(Path(__file__).resolve().parent))  # python -I 时也能找到同目录的脚本
from appendix_tables import srs_requirements  # noqa: E402
from test_tables import SPEC, cells, fill, read_results, read_spec  # noqa: E402

REPO = Path(__file__).resolve().parents[3]
SRS = REPO / "docs" / "02-软件需求规格说明书.md"
HEAD = "| 需求 | 实现状态 | 用例 | 已执行 | 说明 |"
REQ = re.compile(r"(?<![A-Za-z0-9-])(?:FR-[UHWS]\d{2}|SAF-\d{2}|SEC-\d{2}|NFR-\d{2}|KPI-\d{2}|AC-\d{2})(?!\d)")
EXECUTED = ("通过", "部分")


def srs_status() -> dict[str, str]:
    """SRS 第 5 章需求追踪矩阵里每条需求的状态（最后一列）。"""
    text = SRS.read_text(encoding="utf-8")
    section = text[text.index("## 5 需求可追踪性") : text.index("## 6 ")]
    status = {}
    for line in section.splitlines():
        if line.startswith("| ") and not line.startswith("| 需求 |"):
            c = cells(line)
            for rid in REQ.findall(c[0]):
                status[rid] = c[-1]
    return status


def current_rows() -> list[list[str]]:
    rows, on = [], False
    for line in SPEC.read_text(encoding="utf-8").splitlines():
        if line.startswith(HEAD):
            on = True
        elif on and line.startswith("|---"):
            continue
        elif on and line.startswith("| "):
            c = cells(line + " ")
            rows.append(c + [""] * (5 - len(c)))
        elif on:
            break
    if not rows:
        raise SystemExit("09 里没有找到需求追踪表")
    return rows


def main() -> None:
    spec, results = read_spec(), read_results()
    traced: dict[str, list[str]] = {}
    for c in spec.values():
        for rid in dict.fromkeys(REQ.findall(c["trace"])):
            traced.setdefault(rid, []).append(c["id"])
    status = srs_status()
    executed = {i for i, r in results.items() if r["result"] in EXECUTED}
    partial = {i for i, r in results.items() if r["result"] == "部分"}

    out = [HEAD, "|---|---|---|---|---|"]
    with_cases = with_executed = 0
    for rid, old_status, _, _, old_note in current_rows():
        st = status.get(rid, old_status)
        ids = sorted(traced.get(rid, []))
        done = [i for i in ids if i in executed]
        if not ids:
            note = old_note
        elif len(done) == len(ids):
            note = ""
        elif done:
            note = f"{len(ids) - len(done)} 个还没执行"
        elif old_note.startswith("功能待实现") and st.startswith(("已实现", "部分")):
            note = "功能已实现，用例还没执行"
        else:
            note = old_note
        if [i for i in done if i in partial]:
            note = "；".join(filter(None, [note, "、".join(i for i in done if i in partial) + " 部分执行"]))
        with_cases += bool(ids)
        with_executed += bool(done)
        count = f"{len(done)}/{len(ids)}" if ids else "—"
        out.append(f"| {rid} | {st} | {'、'.join(ids) or '—'} | {count} | {note} |")
    fill(SPEC, {"trace": "\n".join(out)})

    print(f"需求 {len(out) - 2} 条：有用例的 {with_cases} 条，其中至少有 1 个用例已执行的 {with_executed} 条")
    # 优先级可能写成“P0（通知）/ P1（实况窗）”，按开头算
    p0 = {rid for rid, r in srs_requirements().items() if r["priority"].startswith("P0")}
    waiting = sorted({i for rid in p0 for i in traced.get(rid, []) if i not in executed})
    print(f"P0 需求的用例里还没执行的 {len(waiting)} 个：")
    for i in waiting:
        print(f"  {i} {spec[i]['name']}")


if __name__ == "__main__":
    main()
