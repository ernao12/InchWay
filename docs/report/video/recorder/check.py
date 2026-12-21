"""口播录音检查：语音识别 + 和稿子按拼音逐字对比，标出疑似读错、太小声、爆音。

两个识别模型（Paraformer、SenseVoice）都和稿子对不上的地方才算读错，减少模型自己听错造成的误报；
比的是不带声调的拼音，同音字不算错。一遍录音里读错后又从头重读的，自动取最后完整的那一遍。

用法（仓库根目录，用 build/demo-video/.venv 里的 Python）：
  python -I docs/report/video/recorder/check.py --worker        # 常驻进程，录音页服务（server.mjs）调用
  python -I docs/report/video/recorder/check.py <wav>...        # 直接检查，结果写在同名 .check.json
  python -I docs/report/video/recorder/check.py --inbox <文件>   # 手机等录的长文件：切段、按内容对上编号
"""

from __future__ import annotations

import glob
import json
import os
import re
import subprocess
import sys
import time
from pathlib import Path

import numpy as np
import sherpa_onnx
from pypinyin import Style, lazy_pinyin

REPO = Path(__file__).resolve().parents[4]
MODELS = REPO / "build/demo-video/models"
RAW = Path(os.environ.get("INCHWAY_VOICE_RAW", REPO / "build/demo-video/voice/raw"))
SEGMENTS = Path(__file__).resolve().parents[1] / "segments.json"
SR = 16000

# 录音页按空格的键盘声：开头、结尾各切掉一点再分析
CLICK_HEAD, CLICK_TAIL = 0.15, 0.2
QUIET_DB = -42.0  # 说话部分的平均电平低于这个值算太小声
CLIP_SAMPLES = 10  # 满幅采样超过这么多算爆音


def find(pattern: str) -> str:
    hits = sorted(glob.glob(str(MODELS / pattern), recursive=True))
    if not hits:
        raise FileNotFoundError(f"找不到模型文件：{MODELS / pattern}")
    return hits[0]


class Models:
    def __init__(self) -> None:
        threads = max(2, (os.cpu_count() or 4) // 2)
        para_dir = Path(find("paraformer/*/model*.onnx")).parent
        self.para = sherpa_onnx.OfflineRecognizer.from_paraformer(
            paraformer=find("paraformer/*/model*.onnx"), tokens=str(para_dir / "tokens.txt"), num_threads=threads
        )
        sv_dir = Path(find("sensevoice/*/model*.onnx")).parent
        self.sv = sherpa_onnx.OfflineRecognizer.from_sense_voice(
            model=find("sensevoice/*/model*.onnx"),
            tokens=str(sv_dir / "tokens.txt"),
            num_threads=threads,
            language="zh",
            use_itn=False,
        )
        self.vad_model = find("vad/silero_vad.onnx")

    def recognize(self, rec, samples: np.ndarray) -> dict:
        stream = rec.create_stream()
        stream.accept_waveform(SR, samples)
        rec.decode_stream(stream)
        r = stream.result
        return {"text": r.text.strip(), "tokens": list(r.tokens), "timestamps": [float(t) for t in r.timestamps]}

    def speech_regions(self, samples: np.ndarray, min_silence: float = 0.25) -> list[tuple[float, float]]:
        cfg = sherpa_onnx.VadModelConfig()
        cfg.silero_vad.model = self.vad_model
        cfg.silero_vad.threshold = 0.5
        cfg.silero_vad.min_silence_duration = min_silence
        cfg.silero_vad.min_speech_duration = 0.12
        cfg.silero_vad.window_size = 512
        cfg.sample_rate = SR
        vad = sherpa_onnx.VoiceActivityDetector(cfg, buffer_size_in_seconds=max(60, len(samples) / SR + 5))
        regions = []
        padded = np.concatenate([samples, np.zeros(SR, dtype=np.float32)])
        for i in range(0, len(padded), 512):
            vad.accept_waveform(padded[i : i + 512])
            while not vad.empty():
                seg = vad.front
                regions.append((seg.start / SR, (seg.start + len(seg.samples)) / SR))
                vad.pop()
        vad.flush()
        while not vad.empty():
            seg = vad.front
            regions.append((seg.start / SR, (seg.start + len(seg.samples)) / SR))
            vad.pop()
        return [(s, min(e, len(samples) / SR)) for s, e in regions if s < len(samples) / SR]


# ---------- 音频 ----------
def decode(path: Path, rate: int) -> np.ndarray:
    out = subprocess.run(
        ["ffmpeg", "-v", "error", "-i", str(path), "-ac", "1", "-ar", str(rate), "-f", "f32le", "-"],
        capture_output=True,
        check=True,
    ).stdout
    return np.frombuffer(out, dtype=np.float32).copy()


def db(x: float) -> float:
    return 20 * np.log10(max(x, 1e-9))


# ---------- 文字 → 拼音 ----------
DIGITS = "零一二三四五六七八九"


def int_zh(n: int) -> str:
    if n == 0:
        return "零"

    def four(x: int) -> str:
        s, zero = "", False
        for power, unit in ((3, "千"), (2, "百"), (1, "十"), (0, "")):
            d = x // 10**power % 10
            if d == 0:
                zero = bool(s)
            else:
                s += ("零" if zero else "") + DIGITS[d] + unit
                zero = False
        return s

    yi, rest = divmod(n, 10**8)
    wan, ge = divmod(rest, 10**4)
    s = ""
    if yi:
        s += four(yi) + "亿"
    if wan:
        s += ("零" if yi and wan < 1000 else "") + four(wan) + "万"
    if ge:
        s += ("零" if (yi or wan) and ge < 1000 else "") + four(ge)
    return s[1:] if s.startswith("一十") else s


def numbers_to_zh(text: str) -> str:
    def number(m: re.Match) -> str:
        whole, frac = m.group(1), m.group(2)
        s = int_zh(int(whole)) if len(whole) <= 12 else "".join(DIGITS[int(c)] for c in whole)
        if frac:
            s += "点" + "".join(DIGITS[int(c)] for c in frac)
        return s

    text = re.sub(r"(\d+)(?:\.(\d+))?\s*%", lambda m: "百分之" + number(m), text)
    return re.sub(r"(\d+)(?:\.(\d+))?", number, text)


FUZZY = [(r"^zh", "z"), (r"^ch", "c"), (r"^sh", "s"), (r"^l", "n"), (r"ng$", "n")]


def fuzzy(syllable: str) -> str:
    if syllable == "liang":
        return "er"  # 两 / 二 都算对
    for a, b in FUZZY:
        syllable = re.sub(a, b, syllable)
    return syllable


def tokens(text: str) -> list[dict]:
    """拆成可比较的单位：每个汉字一个（带它在原文里的位置），英文单词一个（标为通配）。"""
    text = numbers_to_zh(text)
    out = []
    for m in re.finditer(r"[A-Za-z]+|[一-鿿]", text):
        piece = m.group(0)
        if piece[0].isascii():
            out.append({"key": piece.lower(), "wild": True, "pos": m.start(), "text": piece})
        else:
            py = lazy_pinyin(piece, style=Style.NORMAL)[0]
            out.append({"key": fuzzy(py), "wild": False, "pos": m.start(), "text": piece})
    return out


def align(ref: list[dict], hyp: list[dict]) -> tuple[int, list[tuple[int | None, int | None]]]:
    """编辑距离对齐。稿子里的英文单词是通配，可以吞掉 0–3 个识别出的单位（英文常被识别成谐音字）。"""
    n, m = len(ref), len(hyp)
    INF = 10**9
    dp = [[INF] * (m + 1) for _ in range(n + 1)]
    back: list[list[tuple] | None] = [[None] * (m + 1) for _ in range(n + 1)]
    dp[0][0] = 0
    for i in range(n + 1):
        for j in range(m + 1):
            if dp[i][j] >= INF:
                continue
            c = dp[i][j]
            if i < n and ref[i]["wild"]:
                for k in range(0, 4):
                    if j + k <= m and c < dp[i + 1][j + k]:
                        dp[i + 1][j + k], back[i + 1][j + k] = c, ("wild", i, j, k)
            if i < n and j < m and not ref[i]["wild"]:
                cost = 0 if ref[i]["key"] == hyp[j]["key"] else 1
                if c + cost < dp[i + 1][j + 1]:
                    dp[i + 1][j + 1], back[i + 1][j + 1] = c + cost, ("sub", i, j)
            if i < n and not ref[i]["wild"] and c + 1 < dp[i + 1][j]:
                dp[i + 1][j], back[i + 1][j] = c + 1, ("del", i, j)
            if j < m:
                cost = 0 if hyp[j]["wild"] and i > 0 and ref[i - 1]["wild"] else 1
                if c + cost < dp[i][j + 1]:
                    dp[i][j + 1], back[i][j + 1] = c + cost, ("ins", i, j)
    pairs: list[tuple[int | None, int | None]] = []
    i, j = n, m
    while (i, j) != (0, 0):
        op = back[i][j]
        if op[0] == "wild":
            _, i0, j0, k = op
            pairs.append((i0, None))
            i, j = i0, j0
        elif op[0] == "sub":
            _, i0, j0 = op
            pairs.append((i0, j0) if ref[i0]["key"] == hyp[j0]["key"] else (i0, -1 - j0))
            i, j = i0, j0
        elif op[0] == "del":
            pairs.append((op[1], -1))
            i, j = op[1], op[2]
        else:
            _, i0, j0 = op
            pairs.append((None, j0) if not (hyp[j0]["wild"] and i0 > 0 and ref[i0 - 1]["wild"]) else (None, None))
            i, j = i0, j0
    pairs.reverse()
    return dp[n][m], pairs


def wrong_positions(ref: list[dict], hyp: list[dict]) -> tuple[int, set[int], set[int]]:
    """返回 (距离, 读错/漏读的稿子位置, 多读的插入点：插在稿子第 i 个单位之前)。"""
    dist, pairs = align(ref, hyp)
    wrong, extra = set(), set()
    next_ref = 0
    for r, h in pairs:
        if r is not None:
            next_ref = r + 1
            if h is not None and h < 0:
                wrong.add(r)
        elif h is not None:
            extra.add(next_ref)
    return dist, wrong, extra


def spans(ref_text: str, ref: list[dict], positions: set[int]) -> list[str]:
    out, run = [], []
    for i in sorted(positions):
        if run and i != run[-1] + 1:
            out.append(run)
            run = []
        run.append(i)
    if run:
        out.append(run)
    words = []
    for run in out:
        a, b = max(0, run[0] - 1), min(len(ref) - 1, run[-1] + 1)
        words.append(ref_text[ref[a]["pos"] : ref[b]["pos"] + len(ref[b]["text"])])
    return words


# ---------- 检查一遍录音 ----------
def check(models: Models, wav: Path, seg: dict, from_recorder: bool) -> dict:
    full = decode(wav, SR)
    native = decode(wav, 48000)
    duration = len(full) / SR
    head = CLICK_HEAD if from_recorder else 0.0
    tail = CLICK_TAIL if from_recorder else 0.0
    usable = full[int(head * SR) : max(int(head * SR), len(full) - int(tail * SR))]
    regions = [(s + head, e + head) for s, e in models.speech_regions(usable)]
    result: dict = {"file": wav.name, "id": seg["id"], "checkedAt": time.strftime("%Y-%m-%d %H:%M:%S"), "duration": round(duration, 2)}
    issues, notes = [], []
    if not regions:
        result.update(ok=False, issues=[{"kind": "silent", "msg": "没有录到说话声，检查一下麦克风"}], notes=[])
        return result

    ref = tokens(seg["voice"])
    # 读错后从头重读：从每个较长停顿之后开始各试一次，取和稿子最接近的那一段（一样接近时取靠后的）
    starts = [0] + [k for k in range(1, len(regions)) if regions[k][0] - regions[k - 1][1] >= 0.45]
    best = None
    for k in starts[-5:] if len(starts) > 5 else starts:
        a, b = max(0.0, regions[k][0] - 0.15), min(duration, regions[-1][1] + 0.2)
        piece = full[int(a * SR) : int(b * SR)]
        para = models.recognize(models.para, piece)
        dist, _, _ = wrong_positions(ref, tokens(para["text"]))
        if best is None or dist <= best[0]:
            best = (dist, k, a, b, para, piece)
    _, k, a, b, para, piece = best
    sv = models.recognize(models.sv, piece)
    # SenseVoice 输出里可能带 <|zh|> 之类的标签
    sv["text"] = re.sub(r"<\|[^|]*\|>", "", sv["text"]).strip()

    _, wrong_p, extra_p = wrong_positions(ref, tokens(para["text"]))
    _, wrong_s, extra_s = wrong_positions(ref, tokens(sv["text"]))
    wrong = wrong_p & wrong_s
    extra = extra_p & extra_s
    if wrong or extra:
        words = spans(seg["voice"], ref, wrong | {min(i, len(ref) - 1) for i in extra})
        where = "、".join(f"“{w}”" for w in words[:3])
        msg = f"{where}这里好像读得和稿子不一样"
        if wrong and min(wrong) <= 1:
            msg = f"开头好像没录上（按空格后停半秒再读）；{msg}"
        elif wrong and max(wrong) >= len(ref) - 2:
            msg = f"结尾好像没录完整（读完停半秒再按空格）；{msg}"
        issues.append({"kind": "misread", "msg": msg, "words": words})

    speech = np.concatenate([native[int(s * 48000) : int(e * 48000)] for s, e in regions if s >= a - 0.01])
    level = db(float(np.sqrt(np.mean(speech**2)))) if len(speech) else -120.0
    clipped = int(np.sum(np.abs(native) >= 0.999))
    if level < QUIET_DB:
        issues.append({"kind": "quiet", "msg": f"声音太小（{level:.0f} dB），离麦克风近一点或调大输入音量"})
    if clipped > CLIP_SAMPLES:
        issues.append({"kind": "clip", "msg": "声音太大有爆音，离麦克风远一点或调小输入音量"})
    gaps = [regions[i][0] - regions[i - 1][1] for i in range(k + 1, len(regions))]
    if gaps and max(gaps) > 2.0:
        notes.append(f"中间有 {max(gaps):.1f} 秒的停顿，剪辑时会缩短")
    # 底噪：每 50 毫秒算一次电平，取最安静的 10%
    frames = native[: len(native) // 2400 * 2400].reshape(-1, 2400)
    if len(frames) >= 10:
        noise = db(float(np.percentile(np.sqrt(np.mean(frames**2, axis=1)), 10)))
        if noise > -55:
            notes.append(f"背景噪声偏大（{noise:.0f} dB），剪辑时会降噪")
    if k > 0:
        notes.append(f"这一遍中间重读过，用 {a:.1f} 秒以后的那一遍")

    result.update(
        ok=not issues,
        issues=issues,
        notes=notes,
        heard=para["text"],
        asr={"paraformer": para["text"], "sensevoice": sv["text"]},
        use={"start": round(a, 3), "end": round(b, 3)},
        speech=[[round(s, 3), round(e, 3)] for s, e in regions if s >= a - 0.01],
        # 每个字的开始时间（SenseVoice 给时间戳，Paraformer 这版不给），用于字幕和画面动作对时
        words=[[t, round(a + ts, 3)] for t, ts in zip(sv["tokens"], sv["timestamps"]) if not t.startswith("<|")],
        levelDb=round(level, 1),
        clipped=clipped,
    )
    return result


def check_file(models: Models, wav: Path, segs: dict) -> dict:
    seg_id = wav.name.split("-")[0]
    result = check(models, wav, segs[seg_id], from_recorder="-inbox-" not in wav.name)
    wav.with_suffix(".check.json").write_text(json.dumps(result, ensure_ascii=False, indent=2), encoding="utf-8")
    return result


# ---------- 长录音：切段并对上编号 ----------
def similarity(ref: list[dict], hyp: list[dict]) -> float:
    if not ref:
        return 0.0
    dist, _ = align(ref, hyp)
    return 1 - dist / max(len(ref), 1)


def split_inbox(models: Models, path: Path, segs: dict) -> list[str]:
    full = decode(path, SR)
    regions = models.speech_regions(full, min_silence=0.3)
    # 停顿 0.7 秒以上算两句
    utterances: list[list[float]] = []
    for s, e in regions:
        if utterances and s - utterances[-1][1] < 0.7:
            utterances[-1][1] = e
        else:
            utterances.append([s, e])
    order = list(segs)
    refs = {sid: tokens(segs[sid]["voice"]) for sid in order}
    found: list[tuple[str, float, float]] = []
    for s, e in utterances:
        a, b = max(0.0, s - 0.15), min(len(full) / SR, e + 0.2)
        para = models.recognize(models.para, full[int(a * SR) : int(b * SR)])
        hyp = tokens(para["text"])
        if len(hyp) < 3:
            continue
        scored = sorted(((similarity(refs[sid], hyp), sid) for sid in order), reverse=True)
        score, sid = scored[0]
        # 两段连着读、中间没停顿：和最像的几段各自的前后相邻段拼起来比
        pair_best = None
        for _, cand in scored[:3]:
            i = order.index(cand)
            for p in (i - 1, i):
                if 0 <= p < len(order) - 1:
                    sc = similarity(refs[order[p]] + refs[order[p + 1]], hyp)
                    if pair_best is None or sc > pair_best[0]:
                        pair_best = (sc, p)
        if pair_best and pair_best[0] > score + 0.15 and pair_best[0] >= 0.6:
            i = pair_best[1]
            first, second = order[i], order[i + 1]
            # 在第二段第一个字的时间点切开（没有时间戳时按字数比例）
            cut = a + (b - a) * len(refs[first]) / (len(refs[first]) + len(refs[second]))
            sv = models.recognize(models.sv, full[int(a * SR) : int(b * SR)])
            sv_tokens = [(t, ts) for t, ts in zip(sv["tokens"], sv["timestamps"]) if not t.startswith("<|")]
            if sv_tokens:
                sv_hyp = tokens("".join(t for t, _ in sv_tokens))
                # tokens() 按字拆，SenseVoice 的英文词元可能是整词：按字数映射回词元的时间
                starts_by_char = []
                for t, ts in sv_tokens:
                    starts_by_char += [ts] * max(1, len(tokens(t)))
                _, pairs = align(refs[first] + refs[second], sv_hyp)
                for r, h in pairs:
                    if r is not None and r >= len(refs[first]) and h is not None and h >= 0 and h < len(starts_by_char):
                        cut = a + starts_by_char[h] - 0.12
                        break
            found += [(first, a, cut), (second, cut, b)]
        elif score >= 0.5:
            # 同一段读错后接着重读的，和前一句并成一遍，检查时取最后完整的那次
            if found and found[-1][0] == sid and s - found[-1][2] < 4.0:
                found[-1] = (sid, found[-1][1], b)
            else:
                found.append((sid, a, b))
    RAW.mkdir(parents=True, exist_ok=True)
    stem = re.sub(r"[^A-Za-z0-9_]+", "_", path.stem)[:24] or "file"
    stamp = time.strftime("%m%d%H%M%S")
    outputs = []
    for n, (sid, a, b) in enumerate(found, 1):
        out = RAW / f"{sid}-inbox-{stamp}{stem}-{n:03d}.wav"
        subprocess.run(
            ["ffmpeg", "-v", "error", "-y", "-ss", f"{a:.3f}", "-to", f"{b:.3f}", "-i", str(path),
             "-ac", "1", "-ar", "48000", "-c:a", "pcm_s16le", str(out)],
            check=True,
        )
        outputs.append(str(out))
    return outputs


def load_segments() -> dict:
    return {s["id"]: s for s in json.loads(SEGMENTS.read_text(encoding="utf-8"))["segments"]}


def main() -> None:
    sys.stdout.reconfigure(encoding="utf-8", line_buffering=True)
    args = sys.argv[1:]
    models = Models()
    if args[:1] == ["--worker"]:
        print(json.dumps({"ready": True}), flush=True)
        for line in sys.stdin:
            job = line.strip()
            if not job:
                continue
            kind, _, target = job.partition(" ")
            try:
                segs = load_segments()
                if kind == "check":
                    r = check_file(models, Path(target), segs)
                    print(json.dumps({"job": job, "ok": r["ok"]}, ensure_ascii=False), flush=True)
                elif kind == "inbox":
                    takes = split_inbox(models, Path(target), segs)
                    print(json.dumps({"job": job, "takes": takes}, ensure_ascii=False), flush=True)
                else:
                    print(json.dumps({"job": job, "error": f"不认识的任务：{kind}"}, ensure_ascii=False), flush=True)
            except Exception as e:  # noqa: BLE001 - 常驻进程不能因为一个文件出错就退出
                print(json.dumps({"job": job, "error": repr(e)}, ensure_ascii=False), flush=True)
        return
    segs = load_segments()
    if args[:1] == ["--inbox"]:
        for f in args[1:]:
            for t in split_inbox(models, Path(f), segs):
                r = check_file(models, Path(t), segs)
                print(f"{Path(t).name}: {'通过' if r['ok'] else '；'.join(i['msg'] for i in r['issues'])}  ｜ {r.get('heard', '')}")
        return
    for f in args:
        r = check_file(models, Path(f), segs)
        print(f"{Path(f).name}: {'通过' if r['ok'] else '；'.join(i['msg'] for i in r['issues'])}  ｜ {r.get('heard', '')}")


if __name__ == "__main__":
    main()
