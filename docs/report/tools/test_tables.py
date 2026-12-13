"""从《软件测试说明》（09）和《软件测试报告》（10）生成报告第 9 章的用例表、统计表和附录 C 的完整用例表。

用例的步骤、预期取自 09 第 4 章；结果取自 10 中表头为“编号 | 用例 | 执行方式 | 结果 | 说明”的表，
同一用例以后出现的为准（4.6 节第 2 轮补测覆盖 4.4 节第 1 轮）。生成的内容写进报告里
`<!-- gen:名字 -->` 和 `<!-- /gen -->` 之间，其余文字不动；用例或结果变了重新运行即可。

在仓库根目录运行（任何 Python 3.10+）：
    python -X utf8 docs/report/tools/test_tables.py
"""

from __future__ import annotations

import re
from collections import Counter
from pathlib import Path

REPO = Path(__file__).resolve().parents[3]
SPEC = REPO / "docs" / "09-软件测试说明.md"
RESULT = REPO / "docs" / "10-软件测试报告.md"
CH9 = REPO / "docs" / "report" / "09-系统测试.md"
APPENDIX = REPO / "docs" / "report" / "13-附录.md"
MODULES = {
    "M01": "账号、权限与系统配置",
    "M02": "随手拍上报",
    "M03": "AI 识别与隐私打码",
    "M04": "可信度融合",
    "M05": "人工复核",
    "M06": "障碍地图与详情",
    "M07": "画像路线",
    "M08": "整改工单",
    "M09": "志愿者与求助",
    "M10": "统计看板",
    "M11": "鸿蒙出行预警",
    "NF": "非功能",
}
PER_MODULE = 6  # 第 9 章每个模块列几个用例（完整表在附录 C）
MUST = {"TC-M02-05", "TC-M03-16", "TC-M04-01", "TC-M11-16", "TC-M11-17"}  # 一定列出的用例
TYPE_ORDER = ("功能", "边界", "异常", "安全", "可靠", "性能", "兼容", "易用")


def cells(line: str) -> list[str]:
    return [c.strip() for c in line.strip().strip("|").split(" | ")]


def read_spec() -> dict[str, dict]:
    cases = {}
    for line in SPEC.read_text(encoding="utf-8").splitlines():
        if line.startswith("| TC-"):
            c = cells(line)
            if len(c) != 8:
                raise SystemExit(f"09 里这一行不是 8 列：{line[:80]}")
            cases[c[0]] = dict(zip(("id", "name", "type", "end", "input", "expected", "trace", "how"), c, strict=True))
    return cases


def read_results() -> dict[str, dict]:
    results, in_table = {}, False
    for line in RESULT.read_text(encoding="utf-8").splitlines():
        if line.startswith("| 编号 | 用例 | 执行方式 | 结果 | 说明 |"):
            in_table = True
        elif not line.startswith("|"):
            in_table = False
        elif in_table and line.startswith("| TC-"):
            c = cells(line + " ")
            c += [""] * (5 - len(c))
            results[c[0]] = {"how": c[2], "result": c[3].replace("*", ""), "note": c[4]}
    return results


def module_of(case_id: str) -> str:
    return case_id.split("-")[1]


def short(text: str, limit: int = 120) -> str:
    text = re.sub(r"`([^`]*)`", r"\1", text)
    return text if len(text) <= limit else text[: limit - 1] + "…"


def actual(r: dict | None) -> tuple[str, str]:
    if r is None:
        return "—", "未执行"
    if r["result"] == "通过":
        return ("与预期一致" + (f"（{r['note']}）" if r["note"] else "")), "通过"
    if r["result"] == "部分":
        return r["note"] or "部分符合", "部分"
    return "—", f"未执行（{r['note']}）" if r["note"] else "未执行"


def pick(cases: list[dict]) -> list[dict]:
    chosen = [c for c in cases if c["id"] in MUST]
    by_type: dict[str, list[dict]] = {}
    for c in cases:
        by_type.setdefault(c["type"], []).append(c)
    order = [t for t in TYPE_ORDER if t in by_type] + [t for t in by_type if t not in TYPE_ORDER]
    while len(chosen) < min(PER_MODULE, len(cases)):
        progressed = False
        for t in order:
            rest = [c for c in by_type[t] if c not in chosen]
            if rest and len(chosen) < PER_MODULE:
                chosen.append(rest[0])
                progressed = True
        if not progressed:
            break
    return sorted(chosen, key=lambda c: c["id"])


def module_table(mod: str, cases: list[dict], results: dict) -> str:
    stat = Counter(actual(results.get(c["id"]))[1].split("（")[0] for c in cases)
    head = (
        f"本模块用例 {len(cases)} 个：通过 {stat['通过']}、部分 {stat['部分']}、未执行 {stat['未执行']}；"
        f"下表列出其中 {len(pick(cases))} 个，完整的见附录 C。\n\n"
    )
    rows = ["| 测试编号 | 测试内容 | 输入 | 预期输出 | 实际输出 | 测试结果 |", "|---|---|---|---|---|---|"]
    for c in pick(cases):
        out, res = actual(results.get(c["id"]))
        rows.append(
            f"| {c['id']} | {c['name']} | {short(c['input'])} | {short(c['expected'])} | {short(out)} | {res} |"
        )
    return head + "\n".join(rows)


def stats_table(by_mod: dict[str, list[dict]], results: dict) -> str:
    rows = ["| 模块 | 用例数 | 通过 | 部分 | 未执行 | 通过率（已执行的） |", "|---|---|---|---|---|---|"]
    total = Counter()
    for mod, cases in by_mod.items():
        s = Counter(actual(results.get(c["id"]))[1].split("（")[0] for c in cases)
        done = s["通过"] + s["部分"]
        total.update(s)
        total["用例"] += len(cases)
        rate = f"{s['通过'] / done:.1%}" if done else "—"
        rows.append(f"| {mod} {MODULES[mod]} | {len(cases)} | {s['通过']} | {s['部分']} | {s['未执行']} | {rate} |")
    done = total["通过"] + total["部分"]
    rows.append(
        f"| **合计** | **{total['用例']}** | **{total['通过']}** | **{total['部分']}** | **{total['未执行']}** "
        f"| **{total['通过'] / done:.1%}** |"
    )
    return "\n".join(rows)


def full_table(cases: list[dict], results: dict) -> str:
    rows = ["表 C-1 完整测试用例表", "", "| 编号 | 用例 | 类型 | 端 | 追踪的需求 | 结果 |", "|---|---|---|---|---|---|"]
    for c in cases:
        rows.append(
            f"| {c['id']} | {c['name']} | {c['type']} | {c['end']} | {c['trace']} | {actual(results.get(c['id']))[1]} |"
        )
    return "\n".join(rows)


def fill(path: Path, blocks: dict[str, str]) -> None:
    text = path.read_text(encoding="utf-8")
    for name, body in blocks.items():
        # 标记之间可能为空：开头标记后的换行不吃掉，否则会一直匹配到下一个块的结尾标记
        start = rf"(<!-- gen:{re.escape(name)} -->)"
        pattern = re.compile(start + r"(?:\n(?:(?!<!-- gen:).)*?)?\n(<!-- /gen -->)", re.S)
        if not pattern.search(text):
            raise SystemExit(f"{path.name} 里没有 <!-- gen:{name} --> 标记")
        text = pattern.sub(lambda m, b=body: m.group(1) + "\n" + b + "\n" + m.group(2), text, count=1)
    path.write_text(text, encoding="utf-8", newline="\n")


def main() -> None:
    spec, results = read_spec(), read_results()
    missing = sorted(set(results) - set(spec))
    if missing:
        raise SystemExit(f"10 里有 09 没有的用例：{missing}")
    by_mod: dict[str, list[dict]] = {m: [] for m in MODULES}
    for c in spec.values():
        by_mod[module_of(c["id"])].append(c)
    blocks = {f"cases:{m}": module_table(m, cs, results) for m, cs in by_mod.items()}
    blocks["stats"] = stats_table(by_mod, results)
    fill(CH9, blocks)
    fill(APPENDIX, {"all-cases": full_table(list(spec.values()), results)})
    print(f"用例 {len(spec)} 个，结果 {len(results)} 条；已更新 {CH9.name} 和 {APPENDIX.name}")


if __name__ == "__main__":
    main()
