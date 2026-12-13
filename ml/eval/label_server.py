"""实验一评测集的标注网页（规划 §6.1.5、R24）：逐张显示候选图和预标签，由人确认或改成别的类、定严重度。

预标签来自 WOTR 自带的人工标注框（wotr_select.py 的规则），不是大模型给的；最终标签以人在这里选的为准。
每次保存追加一行到 ml/eval/exp1/labels.jsonl（同一张图以最后一次为准），文件入库，只有图片编号和标签。
图片从 build/datasets/wotr 直接读，不复制、不入库。只监听本机。

在 test 环境运行（仓库根目录；Claude 桌面版的预览配置 label-exp1）：
    python -I -X utf8 ml/eval/label_server.py --port 15190
浏览器打开 http://localhost:15190

标注规则和样例在 ml/eval/exp1/labeling-guide.md，网页里点“标注规则和样例”打开（/guide）；选了类型后，
严重度下方显示该类型的锚点（取自规则第 5.2 节的表）。样例图都不在评测集里。

Antigravity 按同一份规则给的预标签在 ml/eval/exp1/prelabels-antigravity.jsonl
（每行 id、code、severity、reason、confidence），每次请求重新读，边标边出也能看到。
网页里默认收起，点开才显示；标注记录里记下有没有看过（ag_viewed）和当时它给的类型（ag_code），
报告里统计和人工标签的一致比例。

隔几天后的重标（规划 §6.1.5：算标注人自身一致性 Cohen's κ）：加 --relabel 50，从已标的图里固定抽 50 张，
不显示预标签、Antigravity 的意见、WOTR 原标注和第一次的标签，
结果写进 ml/eval/exp1/relabels.jsonl，由 exp1_report.py 算 κ。
"""

from __future__ import annotations

import argparse
import csv
import json
import os
import random
import re
import threading
import time
from http.server import BaseHTTPRequestHandler, ThreadingHTTPServer
from urllib.parse import unquote, urlparse

HERE = os.path.dirname(os.path.abspath(__file__))
REPO = os.path.dirname(os.path.dirname(HERE))
INVALID = "INVALID"
MAX_BODY = 4096


RELABEL_SEED = 20261219
GUIDE = os.path.join(HERE, "exp1", "labeling-guide.md")
PRELABELS = os.path.join(HERE, "exp1", "prelabels-antigravity.jsonl")
TYPE_ROW = re.compile(r"^\|\s*([A-E]\d{2})\b[^|]*\|\s*([^|]+?)\s*\|\s*$")
EXAMPLE_ROW = re.compile(r"^\|\s*(\d{8})\s*\|\s*([^|]+?)\s*\|\s*([^|]+?)\s*\|\s*$")


def read_guide() -> dict:
    """标注规则原文，加上从表里取出的各类型锚点和样例（规则改了刷新网页即可）。"""
    with open(GUIDE, encoding="utf-8") as f:
        text = f.read()
    anchors, examples = {}, []
    for line in text.splitlines():
        if m := TYPE_ROW.match(line):
            anchors[m.group(1)] = m.group(2)
        elif m := EXAMPLE_ROW.match(line):
            examples.append({"id": m.group(1), "label": m.group(2), "why": m.group(3)})
    return {"markdown": text, "anchors": anchors, "examples": examples}


def read_prelabels(ids: set[str]) -> dict[str, dict]:
    """Antigravity 的预标签（同一张图以最后一行为准）；文件不存在或某行不合格时跳过。"""
    out: dict[str, dict] = {}
    if not os.path.exists(PRELABELS):
        return out
    with open(PRELABELS, encoding="utf-8") as f:
        for line in f:
            try:
                r = json.loads(line)
                if str(r["id"]) in ids:
                    out[str(r["id"])] = {
                        "code": str(r["code"]),
                        "severity": int(r.get("severity") or 0),
                        "reason": str(r.get("reason", ""))[:200],
                        "confidence": str(r.get("confidence", "")),
                    }
            except (ValueError, KeyError, TypeError):
                continue
    return out


BLANK = {"suggest_code": "", "suggest_severity": "", "reason": "", "wotr_objects": ""}


class Store:
    def __init__(self, candidates: str, labels: str, taxonomy: str, wotr: str, subset: set[str] | None = None) -> None:
        with open(candidates, encoding="utf-8") as f:
            self.items = list(csv.DictReader(f))
        self.blind = subset is not None  # 重标：只给抽中的图，不带任何提示
        if self.blind:
            self.items = [{**r, **BLANK} for r in self.items if r["id"] in subset]
        self.ids = {r["id"] for r in self.items}
        with open(taxonomy, encoding="utf-8") as f:
            t = json.load(f)
        self.taxonomy = {
            "types": [
                {
                    "code": x["code"],
                    "name": x["name"],
                    "category": x["category"],
                    "example": x.get("example", ""),
                    "defaultSeverity": x["defaultSeverity"],
                }
                for x in t["types"]
            ],
            "categories": t["categories"],
            "severityLevels": t["severityLevels"],
        }
        self.codes = {x["code"] for x in t["types"]} | {INVALID}
        self.labels_path = labels
        self.images = os.path.join(wotr, "JPEGImages")
        self.lock = threading.Lock()

    def labels(self) -> dict[str, dict]:
        latest: dict[str, dict] = {}
        if os.path.exists(self.labels_path):
            with open(self.labels_path, encoding="utf-8") as f:
                for line in f:
                    if line.strip():
                        rec = json.loads(line)
                        latest[rec["id"]] = rec
        return latest

    def save(self, rec: dict) -> int:
        with self.lock:
            os.makedirs(os.path.dirname(self.labels_path), exist_ok=True)
            with open(self.labels_path, "a", encoding="utf-8", newline="\n") as f:
                f.write(json.dumps(rec, ensure_ascii=False) + "\n")
            return len(self.labels())


def make_handler(store: Store, page_path: str, guide_page: str):
    class Handler(BaseHTTPRequestHandler):
        def log_message(self, fmt: str, *args) -> None:  # 安静一点，只记错误
            pass

        def send(self, code: int, body: bytes, kind: str) -> None:
            self.send_response(code)
            self.send_header("Content-Type", kind)
            self.send_header("Content-Length", str(len(body)))
            self.send_header("Cache-Control", "no-store")
            self.end_headers()
            self.wfile.write(body)

        def send_json(self, obj: object, code: int = 200) -> None:
            self.send(code, json.dumps(obj, ensure_ascii=False).encode("utf-8"), "application/json; charset=utf-8")

        def do_GET(self) -> None:  # noqa: N802
            path = urlparse(self.path).path
            if path == "/":
                with open(page_path, "rb") as f:  # 每次重新读，改了页面刷新即可
                    self.send(200, f.read(), "text/html; charset=utf-8")
            elif path == "/api/items":
                self.send_json(
                    {
                        "items": store.items,
                        "labels": store.labels(),
                        "taxonomy": store.taxonomy,
                        "blind": store.blind,
                        "ag": {} if store.blind else read_prelabels(store.ids),
                    }
                )
            elif path == "/api/prelabels":
                self.send_json({} if store.blind else read_prelabels(store.ids))
            elif path == "/api/guide":
                self.send_json(read_guide())
            elif path == "/guide":
                with open(guide_page, "rb") as f:
                    self.send(200, f.read(), "text/html; charset=utf-8")
            elif path.startswith("/img/"):
                image_id = unquote(path[len("/img/") :])
                examples = {e["id"] for e in read_guide()["examples"]}
                if image_id not in store.ids and image_id not in examples:
                    self.send(404, b"not found", "text/plain")
                    return
                with open(os.path.join(store.images, image_id + ".jpg"), "rb") as f:
                    self.send(200, f.read(), "image/jpeg")
            else:
                self.send(404, b"not found", "text/plain")

        def do_POST(self) -> None:  # noqa: N802
            if urlparse(self.path).path != "/api/label":
                self.send(404, b"not found", "text/plain")
                return
            length = int(self.headers.get("Content-Length", "0"))
            if length <= 0 or length > MAX_BODY:
                self.send_json({"error": "请求太大"}, 400)
                return
            try:
                body = json.loads(self.rfile.read(length))
                image_id, code = str(body["id"]), str(body["code"])
                severity = int(body.get("severity", 0))
                note = str(body.get("note", ""))[:200]
                ag_viewed = bool(body.get("ag_viewed", False))
                ag_code = str(body.get("ag_code", ""))[:8]
            except (ValueError, KeyError, TypeError):
                self.send_json({"error": "格式不对"}, 400)
                return
            if image_id not in store.ids or code not in store.codes or not 0 <= severity <= 5:
                self.send_json({"error": "编号、类别或严重度不对"}, 400)
                return
            if code == INVALID:
                severity = 0
            elif severity == 0:
                self.send_json({"error": "有效的障碍要选严重度 1–5"}, 400)
                return
            rec = {
                "id": image_id,
                "code": code,
                "severity": severity,
                "valid": code != INVALID,
                "note": note,
                "suggest_code": str(body.get("suggest_code", "")),
                "ag_code": ag_code,
                "ag_viewed": ag_viewed,
                "t": time.strftime("%Y-%m-%dT%H:%M:%S"),
            }
            self.send_json({"ok": True, "labeled": store.save(rec)})

    return Handler


def main() -> None:
    ap = argparse.ArgumentParser(description=__doc__, formatter_class=argparse.RawDescriptionHelpFormatter)
    ap.add_argument("--port", type=int, default=15190)
    ap.add_argument("--candidates", default=os.path.join(HERE, "exp1", "candidates.csv"))
    ap.add_argument("--labels", default=os.path.join(HERE, "exp1", "labels.jsonl"))
    ap.add_argument("--taxonomy", default=os.path.join(REPO, "data", "taxonomy", "obstacle-types.json"))
    ap.add_argument("--wotr", default=os.path.join(REPO, "build", "datasets", "wotr", "WOTR"))
    ap.add_argument("--relabel", type=int, default=0, help="重标模式：从已标的图里固定抽这么多张")
    ap.add_argument("--relabels", default=os.path.join(HERE, "exp1", "relabels.jsonl"))
    args = ap.parse_args()
    if args.relabel:
        done = sorted(Store(args.candidates, args.labels, args.taxonomy, args.wotr).labels())
        if len(done) < args.relabel:
            raise SystemExit(f"才标了 {len(done)} 张，不够抽 {args.relabel} 张重标")
        subset = set(random.Random(RELABEL_SEED).sample(done, args.relabel))
        store = Store(args.candidates, args.relabels, args.taxonomy, args.wotr, subset)
    else:
        store = Store(args.candidates, args.labels, args.taxonomy, args.wotr)
    handler = make_handler(store, os.path.join(HERE, "label.html"), os.path.join(HERE, "guide.html"))
    server = ThreadingHTTPServer(("127.0.0.1", args.port), handler)
    counts = f"候选 {len(store.items)} 张，已标 {len(store.labels())} 张"
    print(f"标注网页 http://localhost:{args.port} ，{counts}", flush=True)
    server.serve_forever()


if __name__ == "__main__":
    main()
