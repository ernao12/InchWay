"""从 git 提交记录生成仓库根目录的 CHANGELOG.md（版本说明，规划 §12 编码一行）。

提交信息按 Conventional Commits 书写，这里按 ISO 周分节、按类型分组，不含合并提交。
规划原定用 git-cliff 生成，为了不新增下载，改用这个脚本，效果相同。

    python -X utf8 docs/report/tools/changelog.py    # 写 CHANGELOG.md；生成它的那次提交要到下次运行才会列进去
"""

from __future__ import annotations

import argparse
import datetime as dt
import re
import subprocess
from collections import defaultdict
from pathlib import Path

REPO = Path(__file__).resolve().parents[3]
OUT = REPO / "CHANGELOG.md"
SUBJECT = re.compile(r"^(?P<type>[a-z]+)(?:\((?P<scope>[^)]*)\))?!?:\s*(?P<text>.+)$")
TYPES = [
    ("feat", "新功能"),
    ("fix", "修复"),
    ("perf", "性能"),
    ("test", "测试"),
    ("docs", "文档"),
    ("ci", "构建与持续集成"),
    ("build", "构建与持续集成"),
    ("refactor", "其他"),
    ("style", "其他"),
    ("chore", "其他"),
]
TITLE = dict(TYPES)
ORDER = list(dict.fromkeys([*(t for _, t in TYPES), "其他"]))


def commits() -> list[tuple[str, dt.date, str]]:
    fmt = "%h%x1f%ad%x1f%s"
    out = subprocess.run(
        ["git", "log", "--no-merges", f"--format={fmt}", "--date=short"],
        cwd=REPO,
        check=True,
        capture_output=True,
        text=True,
        encoding="utf-8",
    ).stdout
    rows = []
    for line in out.splitlines():
        h, d, s = line.split("\x1f", 2)
        rows.append((h, dt.date.fromisoformat(d), s))
    return rows


def merges() -> list[tuple[dt.date, str]]:
    out = subprocess.run(
        ["git", "log", "--merges", "--format=%ad%x1f%s", "--date=short"],
        cwd=REPO,
        check=True,
        capture_output=True,
        text=True,
        encoding="utf-8",
    ).stdout
    return [(dt.date.fromisoformat(d), s) for d, s in (line.split("\x1f", 1) for line in out.splitlines())]


def render() -> str:
    weeks: dict[tuple[int, int], dict[str, list[str]]] = defaultdict(lambda: defaultdict(list))
    span: dict[tuple[int, int], list[dt.date]] = defaultdict(list)
    for h, d, s in commits():
        y, w, _ = d.isocalendar()
        m = SUBJECT.match(s)
        if m:
            group = TITLE.get(m["type"], "其他")
            text = f"{m['scope']}：{m['text']}" if m["scope"] else m["text"]
        else:
            group, text = "其他", s
        weeks[(y, w)][group].append(f"- {text}（`{h}`）")
        span[(y, w)].append(d)
    merged = defaultdict(list)
    for d, s in merges():
        y, w, _ = d.isocalendar()
        pr = re.search(r"#(\d+) from \S+?/(\S+)", s)
        merged[(y, w)].append(f"- {d:%m-%d} 拉取请求 #{pr[1]} 把 `{pr[2]}` 合并进 `main`" if pr else f"- {d:%m-%d} {s}")

    lines = [
        "# 更新日志",
        "",
        "本文件由 `docs/report/tools/changelog.py` 从提交记录生成，不要手改。提交信息按 Conventional Commits 书写；",
        "按 ISO 周分节（与 `docs/ai-log/` 的周次一致），新的在前，不含合并提交。还没有发布版本，全部记在“未发布”下。",
        "",
        "## 未发布",
    ]
    for key in sorted(weeks, reverse=True):
        days = span[key]
        when = f"{min(days):%m-%d}" if min(days) == max(days) else f"{min(days):%m-%d} ~ {max(days):%m-%d}"
        lines += ["", f"### {key[0]} 年第 {key[1]} 周（{when}）"]
        if merged.get(key):
            lines += ["", "**合并**", "", *merged[key]]
        for group in ORDER:
            items = weeks[key].get(group)
            if items:
                lines += ["", f"**{group}**", "", *items]
    return "\n".join(lines) + "\n"


def main() -> None:
    argparse.ArgumentParser(description=__doc__.splitlines()[0]).parse_args()
    text = render()
    OUT.write_text(text, encoding="utf-8", newline="\n")
    print(f"已写入 {OUT.relative_to(REPO)}：{text.count(chr(10) + '- ')} 条")


if __name__ == "__main__":
    main()
