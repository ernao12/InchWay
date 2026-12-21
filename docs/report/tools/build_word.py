"""将 docs/report/00–13 章 Markdown 拼接、渲染 Mermaid 图并按《24级软件工程期末大作业模板》导出 Word（BL-19）。

用法（仓库根目录，用本机已装的 python-docx、D:\\Tools\\pandoc-3.14 和 D:\\Tools\\mermaid-cli）：
    D:\\Miniconda3\\envs\\test\\python.exe -I -X utf8 docs/report/tools/build_word.py

产物：
    docs/report/inchway-report-draft.docx（同时在 build/report-word/ 留存中间 Markdown 与渲染 PNG）
"""

from __future__ import annotations

import concurrent.futures
import hashlib
import io
import json
import re
import subprocess
from copy import deepcopy
from pathlib import Path

import numpy as np
from docx import Document
from docx.enum.table import WD_ALIGN_VERTICAL, WD_TABLE_ALIGNMENT
from docx.enum.text import WD_ALIGN_PARAGRAPH, WD_LINE_SPACING
from docx.oxml import OxmlElement, parse_xml
from docx.oxml.ns import nsdecls, qn
from docx.shared import Cm, Pt, RGBColor
from PIL import Image

REPO = Path(__file__).resolve().parents[3]
REPORT_DIR = REPO / "docs" / "report"
BUILD_DIR = REPO / "build" / "report-word"
MERMAID_DIR = BUILD_DIR / "mermaid"
OUT_DOCX = REPORT_DIR / "inchway-report-draft.docx"

PANDOC = Path(r"D:\Tools\pandoc-3.14\pandoc-3.14\pandoc.exe")
MMDC = Path(r"D:\Tools\mermaid-cli\node_modules\.bin\mmdc.cmd")
CHROME = Path(r"C:\Program Files\Google\Chrome\Application\chrome.exe")

CHAPTERS = [
    "00-封面与摘要.md",
    "01-绪论.md",
    "02-关键技术概述.md",
    "03-需求分析说明.md",
    "04-算法设计与实现.md",
    "05-系统总体设计.md",
    "06-数据库设计.md",
    "07-系统详细设计.md",
    "08-系统实现.md",
    "09-系统测试.md",
    "10-结论.md",
    "11-参考文献.md",
    "12-致谢.md",
    "13-附录.md",
]

PORTRAIT_TEXT_WIDTH_CM = 14.64
MAX_IMG_WIDTH_CM = 16.4
MAX_IMG_HEIGHT_CM = 22.0
LANDSCAPE_IMG_WIDTH_CM = 26.3
LANDSCAPE_IMG_HEIGHT_CM = 16.8
# 20 CSS px × 2 倍渲染 = 40 PNG px；按 108 px/cm 换算使简单小图恰好呈五号字（~10.5 pt），大图自动撑满版心上限
MERMAID_NATURAL_PX_PER_CM = 108.0


def compact_function_tree_for_word(code: str) -> str:
    """将单列超长三层功能树（如 11 模块 × 56 叶子）重排为 4 列多行网格，避免在 A4 竖页缩成极窄细条。"""
    if not code.lstrip().startswith("flowchart LR"):
        return code
    labels = dict(re.findall(r'\b(ROOT|M\d+|F\d+)\["([^"]+)"\]', code))
    modules = re.findall(r"\bROOT\s*-->\s*(M\d+)\b", code)
    if "ROOT" not in labels or len(modules) < 8:
        return code
    children: dict[str, list[str]] = {}
    for m_id, f_id in re.findall(r"\b(M\d+)\s*-->\s*(F\d+)\b", code):
        children.setdefault(m_id, []).append(f_id)
    total_leaves = sum(len(v) for v in children.values())
    if total_leaves < 30:
        return code

    later_ids: list[str] = []
    for m in re.finditer(r"^\s*class\s+([A-Za-z0-9_,\s]+?)\s+later\s*$", code, flags=re.M):
        later_ids.extend(x.strip() for x in m.group(1).split(",") if x.strip())

    cols = 4
    rows = [modules[i : i + cols] for i in range(0, len(modules), cols)]
    lines = ["flowchart TB", f'  ROOT["{labels["ROOT"]}"]']
    for r_idx, row in enumerate(rows, 1):
        lines.append(f'  subgraph R{r_idx}[" "]')
        lines.append("    direction LR")
        for m_id in row:
            lines.append(f'    subgraph {m_id}["{labels[m_id]}"]')
            lines.append("      direction TB")
            f_list = children.get(m_id, [])
            for f_id in f_list:
                lines.append(f'      {f_id}["{labels[f_id]}"]')
            for a, b in zip(f_list, f_list[1:], strict=False):
                lines.append(f"      {a} ~~~ {b}")
            lines.append("    end")
        for m_a, m_b in zip(row, row[1:], strict=False):
            lines.append(f"    {m_a} ~~~ {m_b}")
        lines.append("  end")
    lines.append("  ROOT --> R1")
    if len(rows) > 1:
        lines.append("  " + " ~~~ ".join(f"R{i}" for i in range(1, len(rows) + 1)))
    for r_idx in range(1, len(rows) + 1):
        lines.append(f"  style R{r_idx} fill:none,stroke:none")
    if later_ids:
        lines.append("  classDef later stroke:#444,stroke-width:1.5px,stroke-dasharray:6 4,fill:#fafafa")
        lines.append(f"  class {','.join(later_ids)} later")
    return "\n".join(lines)


def strip_html_comments(text: str) -> str:
    return re.sub(r"<!--.*?-->", "", text, flags=re.S)


def parse_references(ref_path: Path) -> tuple[dict[str, str], list[str]]:
    """从 11-参考文献.md 的表格读取 键 -> GB/T 7714 著录，保留剩余待补提示行。"""
    text = strip_html_comments(ref_path.read_text(encoding="utf-8"))
    refs: dict[str, str] = {}
    tail_notes: list[str] = []
    for line in text.splitlines():
        s = line.strip()
        if s.startswith("|"):
            parts = [p.strip() for p in s.strip("|").split("|")]
            if len(parts) >= 2 and parts[0] not in ("键", "---") and not set(parts[0]) <= {"-"}:
                refs[parts[0]] = parts[1]
        elif s.startswith("〔"):
            tail_notes.append(s)
    return refs, tail_notes


def _save_lossless_png(rgb: Image.Image, out_path: Path) -> None:
    """若整图无彩色像素则存无损灰度 PNG，否则存无损 RGB PNG，杜绝 256 色量化模糊。"""
    r, g, b = rgb.split()
    if r.tobytes() == g.tobytes() == b.tobytes():
        rgb.convert("L").save(out_path, format="PNG", optimize=True)
    else:
        rgb.save(out_path, format="PNG", optimize=True)


def _stack_disconnected_wide_image(rgb: Image.Image) -> Image.Image:
    """若超宽 Mermaid 图存在贯穿全高的纯白竖缝（无连线的独立子图并排），自动改为上下堆叠以放大字号。"""
    w, h = rgb.size
    if w < 4200 or (w / h) < 2.5:
        return rgb
    gray = np.asarray(rgb.convert("L"))
    col_dark = (gray < 245).sum(axis=0)
    lo, hi = int(w * 0.20), int(w * 0.80)
    white_cols = np.where(col_dark[lo:hi] == 0)[0] + lo
    if len(white_cols) < 20:
        return rgb

    gaps: list[tuple[int, int]] = []
    start = prev = int(white_cols[0])
    for x in white_cols[1:]:
        xi = int(x)
        if xi == prev + 1:
            prev = xi
        else:
            if prev - start + 1 >= 20:
                gaps.append((start, prev))
            start = prev = xi
    if prev - start + 1 >= 20:
        gaps.append((start, prev))
    if not gaps:
        return rgb

    mid = w / 2.0
    gap = min(gaps, key=lambda g_pair: abs((g_pair[0] + g_pair[1]) / 2.0 - mid))
    cut_x = (gap[0] + gap[1]) // 2

    def tight_crop(arr_g: np.ndarray, im_part: Image.Image) -> Image.Image | None:
        ys = np.where((arr_g < 245).any(axis=1))[0]
        xs = np.where((arr_g < 245).any(axis=0))[0]
        if len(ys) == 0 or len(xs) == 0:
            return None
        return im_part.crop((int(xs[0]), int(ys[0]), int(xs[-1]) + 1, int(ys[-1]) + 1))

    left_crop = tight_crop(gray[:, :cut_x], rgb.crop((0, 0, cut_x, h)))
    right_crop = tight_crop(gray[:, cut_x:], rgb.crop((cut_x, 0, w, h)))
    if left_crop is None or right_crop is None:
        return rgb

    pad = 24
    vgap = 72
    new_w = max(left_crop.width, right_crop.width) + pad * 2
    new_h = left_crop.height + right_crop.height + pad * 2 + vgap
    if new_w >= w * 0.85:
        return rgb

    canvas = Image.new("RGB", (new_w, new_h), (255, 255, 255))
    canvas.paste(left_crop, ((new_w - left_crop.width) // 2, pad))
    canvas.paste(right_crop, ((new_w - right_crop.width) // 2, pad + left_crop.height + vgap))
    return canvas


def split_tall_mermaid_if_needed(png_path: Path) -> list[Path]:
    """对超高纵向流程图（h >= 5000 且 h/w >= 1.65）在纯竖箭头缝隙处无损拆分为（上）（续）两页。"""
    with Image.open(png_path) as im:
        w, h = im.size
        if h < 5000 or (h / w) < 1.65:
            return [png_path]
        rgb = im.convert("RGB")
        gray = np.asarray(rgb.convert("L"))

    p1_path = png_path.with_name(f"{png_path.stem}_p1.png")
    p2_path = png_path.with_name(f"{png_path.stem}_p2.png")
    if p1_path.exists() and p2_path.exists() and p1_path.stat().st_size > 200 and p2_path.stat().st_size > 200:
        return [p1_path, p2_path]

    dark = gray < 235
    lo, hi = int(h * 0.34), int(h * 0.66)
    win = 10  # 21 行竖向并集：斜边菱形和文字都会拉宽超限，仅纯竖向连接线宽度 <= 12px
    good: list[int] = []
    for y in range(max(win, lo), min(h - win - 1, hi)):
        union = dark[y - win : y + win + 1].any(axis=0)
        uc = int(union.sum())
        if uc > 65:
            continue
        if uc == 0:
            mr = 0
        else:
            padded = np.concatenate(([False], union, [False]))
            diff = np.diff(padded.astype(np.int8))
            starts = np.where(diff == 1)[0]
            ends = np.where(diff == -1)[0]
            mr = int((ends - starts).max()) if len(starts) else 0
        if mr <= 12:
            good.append(y)
    if not good:
        return [png_path]

    bands: list[list[int]] = []
    cur = [good[0]]
    for y in good[1:]:
        if y == cur[-1] + 1:
            cur.append(y)
        else:
            bands.append(cur)
            cur = [y]
    bands.append(cur)
    mid = h / 2.0
    best = min(bands, key=lambda b: (len(b) < 8, abs((b[0] + b[-1]) / 2.0 - mid)))
    cut_y = (best[0] + best[-1]) // 2

    pad = 24
    part1 = Image.new("RGB", (w, cut_y + pad), (255, 255, 255))
    part1.paste(rgb.crop((0, 0, w, cut_y)), (0, 0))
    part2 = Image.new("RGB", (w, (h - cut_y) + pad), (255, 255, 255))
    part2.paste(rgb.crop((0, cut_y, w, h)), (0, pad))
    _save_lossless_png(part1, p1_path)
    _save_lossless_png(part2, p2_path)
    return [p1_path, p2_path]


def render_one_mermaid(
    idx: int, code: str, pptr_cfg: Path, mmd_cfg: Path, cfg_sig: str
) -> tuple[int, Path]:
    render_code = compact_function_tree_for_word(code)
    digest = hashlib.sha256(f"{cfg_sig}\n{render_code}".encode()).hexdigest()[:16]
    out_png = MERMAID_DIR / f"mmd_{idx:03d}_{digest}.png"
    if out_png.exists() and out_png.stat().st_size > 200:
        return idx, out_png
    mmd_file = MERMAID_DIR / f"mmd_{idx:03d}_{digest}.mmd"
    mmd_file.write_text(render_code, encoding="utf-8", newline="\n")
    cmd = [
        str(MMDC),
        "-i",
        str(mmd_file),
        "-o",
        str(out_png),
        "-p",
        str(pptr_cfg),
        "-c",
        str(mmd_cfg),
        "-s",
        "2",
        "-b",
        "white",
    ]
    proc = subprocess.run(cmd, capture_output=True, text=True, encoding="utf-8", errors="replace", timeout=90)
    if proc.returncode != 0 or not out_png.exists() or out_png.stat().st_size < 200:
        raise RuntimeError(
            f"Mermaid #{idx} 渲染失败 (rc={proc.returncode}):\n{proc.stderr}\n{proc.stdout}\n---CODE---\n{code[:400]}"
        )
    with Image.open(out_png) as im:
        rgb = _stack_disconnected_wide_image(im.convert("RGB"))
        _save_lossless_png(rgb, out_png)
    return idx, out_png


def build_reference_docx(ref_docx: Path) -> None:
    """按《24级软件工程期末大作业模板》规范构建 Pandoc 参考样式模板。"""
    doc = Document()
    for sec in doc.sections:
        sec.page_width = Cm(21.0)
        sec.page_height = Cm(29.7)
        sec.top_margin = Cm(2.54)
        sec.bottom_margin = Cm(2.54)
        sec.left_margin = Cm(3.18)
        sec.right_margin = Cm(3.18)

    def set_style_font(
        style,
        size_pt: float,
        bold: bool = False,
        east_asia: str = "SimSun",
        ascii_font: str = "Times New Roman",
    ):
        style.font.name = ascii_font
        style.font.size = Pt(size_pt)
        style.font.bold = bold
        style.font.color.rgb = RGBColor(0x00, 0x00, 0x00)
        rpr = style.element.get_or_add_rPr()
        rfonts = rpr.find(qn("w:rFonts"))
        if rfonts is None:
            rfonts = OxmlElement("w:rFonts")
            rpr.insert(0, rfonts)
        rfonts.set(qn("w:ascii"), ascii_font)
        rfonts.set(qn("w:hAnsi"), ascii_font)
        rfonts.set(qn("w:eastAsia"), east_asia)
        rfonts.set(qn("w:cs"), ascii_font)

    normal = doc.styles["Normal"]
    set_style_font(normal, 12.0, bold=False)
    normal.paragraph_format.line_spacing_rule = WD_LINE_SPACING.AT_LEAST
    normal.paragraph_format.line_spacing = Pt(20)
    normal.paragraph_format.space_before = Pt(0)
    normal.paragraph_format.space_after = Pt(0)

    for sname in ("Body Text", "First Paragraph", "Compact"):
        if sname in doc.styles:
            st = doc.styles[sname]
            set_style_font(st, 12.0, bold=False)
            st.paragraph_format.line_spacing_rule = WD_LINE_SPACING.AT_LEAST
            st.paragraph_format.line_spacing = Pt(20)
            st.paragraph_format.space_before = Pt(0)
            st.paragraph_format.space_after = Pt(0)

    # 标题 1：三号(16pt)宋体加粗居中，段前1行、段后1行
    h1 = doc.styles["Heading 1"]
    set_style_font(h1, 16.0, bold=True)
    h1.paragraph_format.alignment = WD_ALIGN_PARAGRAPH.CENTER
    h1.paragraph_format.space_before = Pt(12)
    h1.paragraph_format.space_after = Pt(12)
    h1.paragraph_format.line_spacing = Pt(22)
    h1.paragraph_format.keep_with_next = True

    # 标题 2：四号(14pt)宋体加粗，行距20磅
    h2 = doc.styles["Heading 2"]
    set_style_font(h2, 14.0, bold=True)
    h2.paragraph_format.alignment = WD_ALIGN_PARAGRAPH.LEFT
    h2.paragraph_format.space_before = Pt(10)
    h2.paragraph_format.space_after = Pt(6)
    h2.paragraph_format.line_spacing = Pt(20)
    h2.paragraph_format.keep_with_next = True

    # 标题 3：小四号(12pt)宋体加粗，行距20磅
    h3 = doc.styles["Heading 3"]
    set_style_font(h3, 12.0, bold=True)
    h3.paragraph_format.alignment = WD_ALIGN_PARAGRAPH.LEFT
    h3.paragraph_format.space_before = Pt(6)
    h3.paragraph_format.space_after = Pt(4)
    h3.paragraph_format.line_spacing = Pt(20)
    h3.paragraph_format.keep_with_next = True

    # 标题 4：小四号(12pt)宋体，行距20磅
    h4 = doc.styles["Heading 4"]
    set_style_font(h4, 12.0, bold=False)
    h4.paragraph_format.alignment = WD_ALIGN_PARAGRAPH.LEFT
    h4.paragraph_format.space_before = Pt(4)
    h4.paragraph_format.space_after = Pt(2)
    h4.paragraph_format.line_spacing = Pt(20)
    h4.paragraph_format.keep_with_next = True

    if "Source Code" in doc.styles:
        sc = doc.styles["Source Code"]
        set_style_font(sc, 9.5, bold=False, east_asia="SimSun", ascii_font="Consolas")
        sc.paragraph_format.line_spacing = Pt(14)

    doc.save(ref_docx)


def add_page_number_footer(section) -> None:
    footer = section.footer
    p = footer.paragraphs[0] if footer.paragraphs else footer.add_paragraph()
    p.alignment = WD_ALIGN_PARAGRAPH.CENTER
    p.paragraph_format.first_line_indent = Pt(0)
    run = p.add_run()
    run.font.name = "Times New Roman"
    run.font.size = Pt(10.5)
    fld_begin = parse_xml(f'<w:fldChar {nsdecls("w")} w:fldCharType="begin"/>')
    instr = parse_xml(f'<w:instrText {nsdecls("w")} xml:space="preserve"> PAGE </w:instrText>')
    fld_sep = parse_xml(f'<w:fldChar {nsdecls("w")} w:fldCharType="separate"/>')
    fld_end = parse_xml(f'<w:fldChar {nsdecls("w")} w:fldCharType="end"/>')
    run._r.append(fld_begin)
    run._r.append(instr)
    run._r.append(fld_sep)
    run._r.append(fld_end)


def set_run_fonts(
    run,
    size_pt: float | None = None,
    bold: bool | None = None,
    east_asia: str = "SimSun",
    ascii_font: str = "Times New Roman",
) -> None:
    if size_pt is not None:
        run.font.size = Pt(size_pt)
    if bold is not None:
        run.font.bold = bold
    run.font.name = ascii_font
    rpr = run._r.get_or_add_rPr()
    rfonts = rpr.find(qn("w:rFonts"))
    if rfonts is None:
        rfonts = OxmlElement("w:rFonts")
        rpr.insert(0, rfonts)
    rfonts.set(qn("w:ascii"), ascii_font)
    rfonts.set(qn("w:hAnsi"), ascii_font)
    rfonts.set(qn("w:eastAsia"), east_asia)
    rfonts.set(qn("w:cs"), ascii_font)


def style_three_line_table(table) -> None:
    """将表格设为规范三线表（顶线 1.5pt、表头下线 0.75pt、底线 1.5pt，无竖线，五号字体）。"""
    table.alignment = WD_TABLE_ALIGNMENT.CENTER
    tbl_pr = table._tbl.tblPr
    # 清除原有 tblBorders
    for old in tbl_pr.findall(qn("w:tblBorders")):
        tbl_pr.remove(old)
    borders = parse_xml(
        f'<w:tblBorders {nsdecls("w")}>'
        '<w:top w:val="single" w:sz="12" w:space="0" w:color="000000"/>'
        '<w:bottom w:val="single" w:sz="12" w:space="0" w:color="000000"/>'
        '<w:left w:val="none"/>'
        '<w:right w:val="none"/>'
        '<w:insideH w:val="none"/>'
        '<w:insideV w:val="none"/>'
        "</w:tblBorders>"
    )
    tbl_pr.append(borders)

    # 单元格默认内边距
    for old in tbl_pr.findall(qn("w:tblCellMar")):
        tbl_pr.remove(old)
    cell_mar = parse_xml(
        f'<w:tblCellMar {nsdecls("w")}>'
        '<w:top w:w="60" w:type="dxa"/>'
        '<w:bottom w:w="60" w:type="dxa"/>'
        '<w:left w:w="90" w:type="dxa"/>'
        '<w:right w:w="90" w:type="dxa"/>'
        "</w:tblCellMar>"
    )
    tbl_pr.append(cell_mar)

    # 表格宽度 100%
    for old in tbl_pr.findall(qn("w:tblW")):
        tbl_pr.remove(old)
    tbl_pr.append(parse_xml(f'<w:tblW {nsdecls("w")} w:w="5000" w:type="pct"/>'))

    for r_idx, row in enumerate(table.rows):
        tr_pr = row._tr.get_or_add_trPr()
        if tr_pr.find(qn("w:cantSplit")) is None:
            tr_pr.append(OxmlElement("w:cantSplit"))
        if r_idx == 0 and tr_pr.find(qn("w:tblHeader")) is None:
            tr_pr.append(OxmlElement("w:tblHeader"))

        for cell in row.cells:
            cell.vertical_alignment = WD_ALIGN_VERTICAL.CENTER
            tc_pr = cell._tc.get_or_add_tcPr()
            for old in tc_pr.findall(qn("w:tcBorders")):
                tc_pr.remove(old)
            if r_idx == 0:
                tc_pr.append(
                    parse_xml(
                        f'<w:tcBorders {nsdecls("w")}>'
                        '<w:bottom w:val="single" w:sz="6" w:space="0" w:color="000000"/>'
                        "</w:tcBorders>"
                    )
                )
            for p in cell.paragraphs:
                p.paragraph_format.first_line_indent = Pt(0)
                p.paragraph_format.space_before = Pt(1)
                p.paragraph_format.space_after = Pt(1)
                p.paragraph_format.line_spacing = Pt(15)
                if r_idx == 0:
                    # 表头行与下段同页：行不许跨页断开，第一行数据放不下时表头（连同表题）跟着去下一页，不留在页底
                    p.paragraph_format.keep_with_next = True
                for run in p.runs:
                    set_run_fonts(run, size_pt=10.5, bold=(True if r_idx == 0 else None))


def _clone_sect_pr(base_sect_pr, *, landscape: bool) -> OxmlElement:
    """克隆文档基准 sectPr（保留页脚页码引用），按需切换为横向或纵向 A4。"""
    sect = deepcopy(base_sect_pr)
    # 确保分节类型为下一页
    old_type = sect.find(qn("w:type"))
    if old_type is not None:
        sect.remove(old_type)
    type_el = OxmlElement("w:type")
    type_el.set(qn("w:val"), "nextPage")
    pg_sz = sect.find(qn("w:pgSz"))
    if pg_sz is not None:
        pg_sz.addprevious(type_el)
    else:
        sect.append(type_el)
        pg_sz = OxmlElement("w:pgSz")
        sect.append(pg_sz)

    pg_mar = sect.find(qn("w:pgMar"))
    if pg_mar is None:
        pg_mar = OxmlElement("w:pgMar")
        pg_sz.addnext(pg_mar)

    if landscape:
        pg_sz.set(qn("w:w"), "16838")
        pg_sz.set(qn("w:h"), "11906")
        pg_sz.set(qn("w:orient"), "landscape")
        pg_mar.set(qn("w:top"), "794")
        pg_mar.set(qn("w:bottom"), "907")
        pg_mar.set(qn("w:left"), "907")
        pg_mar.set(qn("w:right"), "907")
        pg_mar.set(qn("w:header"), "454")
        pg_mar.set(qn("w:footer"), "454")
        pg_mar.set(qn("w:gutter"), "0")
        # 横向独立图页垂直居中排版，避免宽扁图悬在页顶留白过大
        for old_va in sect.findall(qn("w:vAlign")):
            sect.remove(old_va)
        va = OxmlElement("w:vAlign")
        va.set(qn("w:val"), "center")
        doc_grid = sect.find(qn("w:docGrid"))
        if doc_grid is not None:
            doc_grid.addprevious(va)
        else:
            sect.append(va)
    else:
        for old_va in sect.findall(qn("w:vAlign")):
            sect.remove(old_va)
        pg_sz.set(qn("w:w"), "11906")
        pg_sz.set(qn("w:h"), "16838")
        if qn("w:orient") in pg_sz.attrib:
            del pg_sz.attrib[qn("w:orient")]
        pg_mar.set(qn("w:top"), "1440")
        pg_mar.set(qn("w:bottom"), "1440")
        pg_mar.set(qn("w:left"), "1803")
        pg_mar.set(qn("w:right"), "1803")
        pg_mar.set(qn("w:header"), "851")
        pg_mar.set(qn("w:footer"), "992")
        pg_mar.set(qn("w:gutter"), "0")
    return sect


def _set_paragraph_sect_pr(p_el, sect_pr: OxmlElement) -> None:
    ppr = p_el.find(qn("w:pPr"))
    if ppr is None:
        ppr = OxmlElement("w:pPr")
        p_el.insert(0, ppr)
    for old in ppr.findall(qn("w:sectPr")):
        ppr.remove(old)
    ppr.append(sect_pr)


def _clear_page_break_before(p_el) -> None:
    ppr = p_el.find(qn("w:pPr"))
    if ppr is None:
        return
    for pb in ppr.findall(qn("w:pageBreakBefore")):
        ppr.remove(pb)


def layout_pictures_and_landscape_sections(
    doc: Document, mermaid_hashes: set[str]
) -> tuple[int, int]:
    """自适应缩放全部插图：对宽幅高密度 Mermaid 图自动切独立横向 A4 页，纵向大图放宽至 16.4 cm 居中。"""
    from docx.text.paragraph import Paragraph

    re_fig_cap = re.compile(r"^图\s*[0-9A-E]+-[0-9]+")
    body_sect_pr = doc._body._body.find(qn("w:sectPr"))
    if body_sect_pr is None:
        raise RuntimeError("文档缺少主节 sectPr")

    count = 0
    landscape_count = 0

    for shape in doc.inline_shapes:
        count += 1
        w, h = shape.width, shape.height
        if w <= 0 or h <= 0:
            continue

        # 定位所属段落与嵌入图像像素
        p_el = shape._inline
        while p_el is not None and p_el.tag != qn("w:p"):
            p_el = p_el.getparent()
        if p_el is None:
            continue

        is_mermaid = False
        px_w = px_h = 0
        blips = shape._inline.findall(".//{http://schemas.openxmlformats.org/drawingml/2006/main}blip")
        if blips:
            rid = blips[0].get("{http://schemas.openxmlformats.org/officeDocument/2006/relationships}embed")
            if rid and rid in doc.part.related_parts:
                blob = doc.part.related_parts[rid].blob
                is_mermaid = hashlib.sha256(blob).hexdigest() in mermaid_hashes
                with Image.open(io.BytesIO(blob)) as im:
                    px_w, px_h = im.size

        use_landscape = False
        if is_mermaid and px_w > 0 and px_h > 0:
            p_scale = min(MAX_IMG_WIDTH_CM / px_w, MAX_IMG_HEIGHT_CM / px_h)
            l_scale = min(LANDSCAPE_IMG_WIDTH_CM / px_w, LANDSCAPE_IMG_HEIGHT_CM / px_h)
            p_pxcm = 1.0 / p_scale
            gain = l_scale / p_scale
            if (p_pxcm > 180 and gain >= 1.25) or (p_pxcm > 240 and gain >= 1.14):
                use_landscape = True

        img_p = Paragraph(p_el, doc)

        if use_landscape:
            landscape_count += 1
            # Pandoc 默认按纵向版心（14.64 cm）预先缩小了 shape；横向页需按真实像素比例重新撑满 26.3×16.8 cm
            nat_w = int((px_w / MERMAID_NATURAL_PX_PER_CM) * 360000) if px_w > 0 else w
            nat_h = int((px_h / MERMAID_NATURAL_PX_PER_CM) * 360000) if px_h > 0 else h
            max_w = int(LANDSCAPE_IMG_WIDTH_CM * 360000)
            max_h = int(LANDSCAPE_IMG_HEIGHT_CM * 360000)
            scale = min(1.0, max_w / nat_w, max_h / nat_h)
            shape.width = int(nat_w * scale)
            shape.height = int(nat_h * scale)

            img_p.paragraph_format.left_indent = Pt(0)
            img_p.paragraph_format.right_indent = Pt(0)
            img_p.paragraph_format.space_before = Pt(2)
            img_p.paragraph_format.space_after = Pt(2)
            _clear_page_break_before(p_el)

            # 1) 在图前结束上一段纵向节（若前一段已带 sectPr 则不重复插入）
            prv = p_el.getprevious()
            if prv is not None and prv.tag == qn("w:p"):
                prv_ppr = prv.find(qn("w:pPr"))
                if prv_ppr is None or prv_ppr.find(qn("w:sectPr")) is None:
                    _set_paragraph_sect_pr(prv, _clone_sect_pr(body_sect_pr, landscape=False))
            else:
                sep_p = OxmlElement("w:p")
                p_el.addprevious(sep_p)
                sep_para = Paragraph(sep_p, doc)
                sep_para.paragraph_format.space_before = Pt(0)
                sep_para.paragraph_format.space_after = Pt(0)
                sep_para.paragraph_format.line_spacing_rule = WD_LINE_SPACING.EXACTLY
                sep_para.paragraph_format.line_spacing = Pt(1)
                _set_paragraph_sect_pr(sep_p, _clone_sect_pr(body_sect_pr, landscape=False))

            # 2) 在图题（若紧随其后）或图段落末尾结束当前横向 A4 节
            nxt = p_el.getnext()
            end_el = p_el
            if nxt is not None and nxt.tag == qn("w:p"):
                nxt_txt = Paragraph(nxt, doc).text.strip()
                if re_fig_cap.match(nxt_txt):
                    end_el = nxt
                    Paragraph(nxt, doc).paragraph_format.space_after = Pt(2)
            _set_paragraph_sect_pr(end_el, _clone_sect_pr(body_sect_pr, landscape=True))

            # 3) 若后续紧跟带段前分页的标题，清除冗余 pageBreakBefore 以免出现空白页
            after = end_el.getnext()
            if after is not None and after.tag == qn("w:p"):
                _clear_page_break_before(after)
        elif is_mermaid and px_w > 0 and px_h > 0:
            # 纵向 Mermaid 大图按 108 px/cm 换算并放宽至 16.4×22.0 cm（小图呈五号字不强行放大）
            nat_w = int((px_w / MERMAID_NATURAL_PX_PER_CM) * 360000)
            nat_h = int((px_h / MERMAID_NATURAL_PX_PER_CM) * 360000)
            max_w = int(MAX_IMG_WIDTH_CM * 360000)
            max_h = int(MAX_IMG_HEIGHT_CM * 360000)
            scale = min(1.0, max_w / nat_w, max_h / nat_h)
            shape.width = int(nat_w * scale)
            shape.height = int(nat_h * scale)
            final_w_cm = shape.width / 360000.0
            if final_w_cm > PORTRAIT_TEXT_WIDTH_CM:
                overhang = (final_w_cm - PORTRAIT_TEXT_WIDTH_CM) / 2.0 + 0.05
                img_p.paragraph_format.left_indent = Cm(-overhang)
                img_p.paragraph_format.right_indent = Cm(-overhang)
        else:
            # 截图、实验图、二维码保持纵向版心上限（不放大超过原尺寸，二维码 3.92 cm 不受影响）
            max_w = int(PORTRAIT_TEXT_WIDTH_CM * 360000)
            max_h = int(21.0 * 360000)
            scale = min(1.0, max_w / w, max_h / h)
            if scale < 1.0:
                shape.width = int(w * scale)
                shape.height = int(h * scale)

    return count, landscape_count


def insert_paragraph_before(paragraph, text: str = ""):
    new_p = OxmlElement("w:p")
    paragraph._p.addprevious(new_p)
    from docx.text.paragraph import Paragraph

    p = Paragraph(new_p, paragraph._parent)
    if text:
        p.add_run(text)
    return p


def add_toc_block_before(paragraph) -> None:
    """在指定段落前插入分页、小三号黑体居中“目  录”和 Word 原生 TOC 域。"""
    title_p = insert_paragraph_before(paragraph)
    title_p.paragraph_format.page_break_before = True
    title_p.paragraph_format.alignment = WD_ALIGN_PARAGRAPH.CENTER
    title_p.paragraph_format.space_before = Pt(12)
    title_p.paragraph_format.space_after = Pt(12)
    title_p.paragraph_format.first_line_indent = Pt(0)
    r = title_p.add_run("目  录")
    set_run_fonts(r, size_pt=15.0, bold=True, east_asia="SimHei", ascii_font="Times New Roman")

    toc_p = insert_paragraph_before(paragraph)
    toc_p.paragraph_format.first_line_indent = Pt(0)
    run = toc_p.add_run()
    set_run_fonts(run, size_pt=12.0, bold=False)
    run._r.append(parse_xml(f'<w:fldChar {nsdecls("w")} w:fldCharType="begin"/>'))
    toc_instr = f'<w:instrText {nsdecls("w")} xml:space="preserve"> TOC \\o "1-3" \\h \\z \\u </w:instrText>'
    run._r.append(parse_xml(toc_instr))
    run._r.append(parse_xml(f'<w:fldChar {nsdecls("w")} w:fldCharType="separate"/>'))
    hint = toc_p.add_run("（在 Word 中右键点击此处选择“更新域 → 更新整个目录”可刷新页码）")
    set_run_fonts(hint, size_pt=10.5, bold=False)
    end_r = toc_p.add_run()
    end_r._r.append(parse_xml(f'<w:fldChar {nsdecls("w")} w:fldCharType="end"/>'))


def postprocess_docx(
    docx_path: Path, cover_info: dict[str, str], mermaid_hashes: set[str]
) -> dict[str, int]:
    doc = Document(docx_path)

    for sec in doc.sections:
        add_page_number_footer(sec)

    # 1. 找到正文中的“摘要”一级标题，把前面的默认封面段落替换为模板格式封面页
    abs_idx = None
    for i, p in enumerate(doc.paragraphs):
        if p.style.name == "Heading 1" and p.text.strip() == "摘要":
            abs_idx = i
            break
    if abs_idx is not None:
        # 删除封面块里原有表格（pandoc 把 00 的封面 markdown 表转成了第一张表）
        if doc.tables:
            first_tbl = doc.tables[0]
            first_cell = first_tbl.rows[0].cells[0].text.strip()
            if first_cell == "项":
                first_tbl._tbl.getparent().remove(first_tbl._tbl)
        # 删除“封面”标题段落
        for p in list(doc.paragraphs[:abs_idx]):
            p._element.getparent().remove(p._element)

        # 在“摘要”段落前重建规范封面页
        abs_p = next(p for p in doc.paragraphs if p.style.name == "Heading 1" and p.text.strip() == "摘要")

        def add_cover_line(
            txt: str,
            size: float,
            bold: bool = False,
            space_before: float = 0,
            space_after: float = 0,
            east_asia: str = "SimSun",
            ascii_font: str = "Times New Roman",
            line_sp: float | None = None,
        ):
            cp = insert_paragraph_before(abs_p)
            cp.paragraph_format.alignment = WD_ALIGN_PARAGRAPH.CENTER
            cp.paragraph_format.first_line_indent = Pt(0)
            cp.paragraph_format.space_before = Pt(space_before)
            cp.paragraph_format.space_after = Pt(space_after)
            if line_sp is not None:
                cp.paragraph_format.line_spacing = Pt(line_sp)
            rr = cp.add_run(txt)
            set_run_fonts(rr, size_pt=size, bold=bold, east_asia=east_asia, ascii_font=ascii_font)
            return cp

        add_cover_line("软件工程期末大作业", 22.0, bold=True, space_before=36, space_after=24, east_asia="SimHei")
        title_cn = cover_info.get("题目", "寸步无碍：城市“微尺度”无障碍路网众包感知与协同出行平台")
        add_cover_line(title_cn, 16.0, bold=True, space_before=12, space_after=12, line_sp=26)
        add_cover_line(
            cover_info.get("英文题目", ""),
            14.0,
            bold=False,
            space_before=6,
            space_after=48,
            ascii_font="Times New Roman",
            line_sp=22,
        )

        for label in ("组长学号姓名", "组员学号姓名", "班级", "专业", "完成时间"):
            val = cover_info.get(label, "〔待补〕")
            add_cover_line(f"{label}：{val}", 14.0, bold=False, space_before=6, space_after=6, line_sp=28)

        # “摘要”另起一页并按模板设为“摘  要”（四号宋体加粗居中）
        abs_p.text = ""
        abs_p.style = doc.styles["Normal"]
        abs_p.paragraph_format.page_break_before = True
        abs_p.paragraph_format.alignment = WD_ALIGN_PARAGRAPH.CENTER
        abs_p.paragraph_format.first_line_indent = Pt(0)
        abs_p.paragraph_format.space_before = Pt(12)
        abs_p.paragraph_format.space_after = Pt(12)
        rr = abs_p.add_run("摘  要")
        set_run_fonts(rr, size_pt=14.0, bold=True)

    # 2. 找到 Abstract 和 “1 绪论”，设置分页、Abstract 样式并在“1 绪论”前插入目录页
    chap1_p = None
    in_abstract_en = False
    for p in doc.paragraphs:
        txt = p.text.strip()
        if p.style.name == "Heading 1" and txt == "Abstract":
            p.style = doc.styles["Normal"]
            p.paragraph_format.page_break_before = True
            p.paragraph_format.alignment = WD_ALIGN_PARAGRAPH.CENTER
            p.paragraph_format.first_line_indent = Pt(0)
            p.paragraph_format.space_before = Pt(12)
            p.paragraph_format.space_after = Pt(12)
            for r in p.runs:
                set_run_fonts(r, size_pt=14.0, bold=True, ascii_font="Times New Roman")
            in_abstract_en = True
            continue
        if p.style.name == "Heading 1" and txt.startswith("1 "):
            chap1_p = p
            in_abstract_en = False
            break
        if in_abstract_en and txt:
            p.paragraph_format.first_line_indent = Pt(0)
            p.paragraph_format.line_spacing = Pt(20)
            if txt.startswith("Keywords:"):
                p.paragraph_format.space_before = Pt(12)
            for r in p.runs:
                set_run_fonts(r, size_pt=12.0, ascii_font="Times New Roman")

    if chap1_p is not None:
        add_toc_block_before(chap1_p)

    # 3. 逐段规范标题、正文缩进、图题、表题、关键词和字体
    re_table_cap = re.compile(r"^表\s*[0-9A-E]+-[0-9]+")
    re_fig_cap = re.compile(r"^图\s*[0-9A-E]+-[0-9]+")
    re_ref_item = re.compile(r"^\[\d+\]\s+")

    paragraphs = doc.paragraphs
    table_caps = 0
    fig_caps = 0
    for i, p in enumerate(paragraphs):
        sname = p.style.name
        txt = p.text.strip()
        has_img = bool(p._element.findall(".//" + qn("w:drawing")))
        nxt_el = p._element.getnext()
        prv_el = p._element.getprevious()
        is_table_cap = bool(re_table_cap.match(txt)) and nxt_el is not None and nxt_el.tag == qn("w:tbl")
        is_fig_cap = (
            bool(re_fig_cap.match(txt))
            and prv_el is not None
            and bool(prv_el.findall(".//" + qn("w:drawing")))
        )

        if sname == "Heading 1":
            p.paragraph_format.page_break_before = True
            p.paragraph_format.alignment = WD_ALIGN_PARAGRAPH.CENTER
            p.paragraph_format.first_line_indent = Pt(0)
            for r in p.runs:
                set_run_fonts(r, size_pt=16.0, bold=True)
        elif sname == "Heading 2":
            p.paragraph_format.first_line_indent = Pt(0)
            for r in p.runs:
                set_run_fonts(r, size_pt=14.0, bold=True)
        elif sname == "Heading 3":
            p.paragraph_format.first_line_indent = Pt(0)
            for r in p.runs:
                set_run_fonts(r, size_pt=12.0, bold=True)
        elif sname == "Heading 4":
            p.paragraph_format.first_line_indent = Pt(0)
            for r in p.runs:
                set_run_fonts(r, size_pt=12.0, bold=False)
        elif has_img:
            p.paragraph_format.alignment = WD_ALIGN_PARAGRAPH.CENTER
            p.paragraph_format.first_line_indent = Pt(0)
            p.paragraph_format.line_spacing_rule = WD_LINE_SPACING.SINGLE
            p.paragraph_format.line_spacing = 1.0
            p.paragraph_format.space_before = Pt(6)
            p.paragraph_format.space_after = Pt(2)
            p.paragraph_format.keep_with_next = True
        elif is_table_cap:
            table_caps += 1
            p.paragraph_format.alignment = WD_ALIGN_PARAGRAPH.CENTER
            p.paragraph_format.first_line_indent = Pt(0)
            p.paragraph_format.space_before = Pt(8)
            p.paragraph_format.space_after = Pt(3)
            p.paragraph_format.line_spacing_rule = WD_LINE_SPACING.AT_LEAST
            p.paragraph_format.line_spacing = Pt(16)
            p.paragraph_format.keep_with_next = True
            for r in p.runs:
                set_run_fonts(r, size_pt=10.5, bold=False)
        elif is_fig_cap:
            fig_caps += 1
            p.paragraph_format.alignment = WD_ALIGN_PARAGRAPH.CENTER
            p.paragraph_format.first_line_indent = Pt(0)
            p.paragraph_format.space_before = Pt(2)
            p.paragraph_format.space_after = Pt(8)
            p.paragraph_format.line_spacing_rule = WD_LINE_SPACING.AT_LEAST
            p.paragraph_format.line_spacing = Pt(16)
            for r in p.runs:
                set_run_fonts(r, size_pt=10.5, bold=False)
            if i > 0 and paragraphs[i - 1]._element.findall(".//" + qn("w:drawing")):
                paragraphs[i - 1].paragraph_format.keep_with_next = True
        elif txt.startswith("关键词："):
            p.paragraph_format.first_line_indent = Pt(0)
            p.paragraph_format.space_before = Pt(12)
            p.paragraph_format.space_after = Pt(6)
            p.text = ""
            r1 = p.add_run("关键词：")
            set_run_fonts(r1, size_pt=14.0, bold=True)
            r2 = p.add_run(txt[len("关键词：") :].strip())
            set_run_fonts(r2, size_pt=12.0, bold=False)
        elif re_ref_item.match(txt):
            p.paragraph_format.first_line_indent = Pt(-18)
            p.paragraph_format.left_indent = Pt(18)
            p.paragraph_format.line_spacing = Pt(18)
            p.paragraph_format.space_after = Pt(2)
            for r in p.runs:
                set_run_fonts(r, size_pt=10.5, bold=False)
        elif sname in ("Source Code", "Preformatted Text"):
            p.paragraph_format.first_line_indent = Pt(0)
            p.paragraph_format.line_spacing = Pt(14)
            for r in p.runs:
                set_run_fonts(r, size_pt=9.5, east_asia="SimSun", ascii_font="Consolas")
        elif sname in ("Normal", "Body Text", "First Paragraph") and txt:
            # 跳过封面居中段落和摘要标题
            if p.paragraph_format.alignment != WD_ALIGN_PARAGRAPH.CENTER and not txt.startswith("Keywords:"):
                p.paragraph_format.first_line_indent = Pt(24)
                p.paragraph_format.line_spacing_rule = WD_LINE_SPACING.AT_LEAST
                p.paragraph_format.line_spacing = Pt(20)
                for r in p.runs:
                    set_run_fonts(r, size_pt=12.0)

    # 4. 全部表格应用标准三线表
    for tbl in doc.tables:
        style_three_line_table(tbl)

    img_count, landscape_count = layout_pictures_and_landscape_sections(doc, mermaid_hashes)

    # 开启打开时自动更新域标志（兜底）
    settings = doc.settings.element
    if settings.find(qn("w:updateFields")) is None:
        settings.append(parse_xml(f'<w:updateFields {nsdecls("w")} w:val="true"/>'))

    doc.save(docx_path)
    return {
        "tables": len(doc.tables),
        "images": img_count,
        "landscape": landscape_count,
        "table_caps": table_caps,
        "fig_caps": fig_caps,
    }


def main() -> None:
    for tool, label in [(PANDOC, "pandoc"), (MMDC, "mermaid-cli"), (CHROME, "Chrome")]:
        if not tool.exists():
            raise SystemExit(f"找不到 {label}: {tool}")

    BUILD_DIR.mkdir(parents=True, exist_ok=True)
    MERMAID_DIR.mkdir(parents=True, exist_ok=True)

    pptr_cfg = BUILD_DIR / "puppeteer.json"
    pptr_json = json.dumps(
        {
            "executablePath": str(CHROME),
            "args": ["--no-sandbox"],
            "defaultViewport": {"width": 1600, "height": 1200},
        },
        ensure_ascii=False,
    )
    pptr_cfg.write_text(pptr_json, encoding="utf-8")
    mmd_cfg = BUILD_DIR / "mermaid-config.json"
    mmd_json = json.dumps(
        {
            "theme": "base",
            "fontFamily": "Microsoft YaHei, SimHei, sans-serif",
            "fontSize": 20,
            "themeVariables": {
                "fontFamily": "Microsoft YaHei, SimHei, sans-serif",
                "fontSize": "20px",
                "background": "#ffffff",
                "mainBkg": "#ffffff",
                "primaryColor": "#ffffff",
                "primaryTextColor": "#000000",
                "primaryBorderColor": "#111111",
                "secondaryColor": "#f5f5f5",
                "secondaryTextColor": "#000000",
                "secondaryBorderColor": "#111111",
                "tertiaryColor": "#ffffff",
                "tertiaryTextColor": "#000000",
                "tertiaryBorderColor": "#111111",
                "lineColor": "#111111",
                "textColor": "#000000",
                "nodeBorder": "#111111",
                "clusterBkg": "#fafafa",
                "clusterBorder": "#333333",
                "defaultLinkColor": "#111111",
                "edgeLabelBackground": "#ffffff",
                "titleColor": "#000000",
                "actorBkg": "#ffffff",
                "actorBorder": "#111111",
                "actorTextColor": "#000000",
                "actorLineColor": "#111111",
                "signalColor": "#111111",
                "signalTextColor": "#000000",
                "labelBoxBkgColor": "#ffffff",
                "labelBoxBorderColor": "#111111",
                "labelTextColor": "#000000",
                "loopTextColor": "#000000",
                "noteBkgColor": "#f5f5f5",
                "noteBorderColor": "#111111",
                "noteTextColor": "#000000",
                "attributeBackgroundColorOdd": "#ffffff",
                "attributeBackgroundColorEven": "#f7f7f7",
                "taskBkgColor": "#d9d9d9",
                "taskBorderColor": "#111111",
                "taskTextColor": "#000000",
                "taskTextDarkColor": "#000000",
                "taskTextOutsideColor": "#000000",
                "activeTaskBkgColor": "#c8c8c8",
                "activeTaskBorderColor": "#111111",
                "sectionBkgColor": "#f5f5f5",
                "sectionBkgColor2": "#ffffff",
                "altSectionBkgColor": "#f5f5f5",
                "gridColor": "#888888",
            },
            "themeCSS": (
                ".node rect, .node circle, .node ellipse, .node polygon, .node path "
                "{ stroke: #111111 !important; stroke-width: 1.8px !important; } "
                ".flowchart-link, .edgePath .path, path.transition "
                "{ stroke: #111111 !important; stroke-width: 1.8px !important; } "
                ".edgeLabel, .edgeLabel p, .edgeLabel span, .label, .nodeLabel, .nodeLabel p "
                "{ color: #000000 !important; fill: #000000 !important; } "
                ".edgeLabel rect { fill: #ffffff !important; opacity: 0.95 !important; } "
                ".classGroup rect, .classBox rect "
                "{ stroke: #111111 !important; stroke-width: 1.6px !important; fill: #ffffff !important; } "
                ".classTitle, .classLabel .label, .classGroup text "
                "{ fill: #000000 !important; color: #000000 !important; } "
                ".relation { stroke: #111111 !important; stroke-width: 1.6px !important; } "
                ".entityBox { fill: #ffffff !important; stroke: #111111 !important; stroke-width: 1.6px !important; } "
                ".entityLabel, .attributeBoxOdd text, .attributeBoxEven text { fill: #000000 !important; } "
                ".relationshipLine { stroke: #111111 !important; stroke-width: 1.6px !important; } "
                ".actor { stroke: #111111 !important; stroke-width: 1.6px !important; fill: #ffffff !important; } "
                ".messageLine0, .messageLine1 { stroke: #111111 !important; stroke-width: 1.6px !important; } "
                ".messageText, .actor text, .labelText, .loopText, .noteText { fill: #000000 !important; } "
                ".statediagram-state rect.basic "
                "{ stroke: #111111 !important; stroke-width: 1.6px !important; fill: #ffffff !important; } "
                ".today { display: none !important; }"
            ),
            "flowchart": {
                "useMaxWidth": False,
                "htmlLabels": True,
                "wrappingWidth": 380,
                "nodeSpacing": 16,
                "rankSpacing": 20,
                "padding": 6,
            },
            "sequence": {
                "useMaxWidth": False,
                "actorMargin": 28,
                "messageMargin": 24,
                "actorFontSize": 18,
                "messageFontSize": 18,
                "noteFontSize": 16,
            },
            "class": {"useMaxWidth": False, "padding": 6},
            "er": {"useMaxWidth": False, "fontSize": 18},
            "state": {"useMaxWidth": False},
            "gantt": {
                "useMaxWidth": False,
                "fontSize": 16,
                "sectionFontSize": 16,
                "barHeight": 26,
                "barGap": 8,
                "leftPadding": 175,
            },
        },
        ensure_ascii=False,
    )
    mmd_cfg.write_text(mmd_json, encoding="utf-8")
    cfg_sig = hashlib.sha256((pptr_json + "\n" + mmd_json).encode()).hexdigest()[:12]

    # 1. 解析参考文献表与封面表
    refs_map, ref_tail_notes = parse_references(REPORT_DIR / "11-参考文献.md")
    cover_text = strip_html_comments((REPORT_DIR / "00-封面与摘要.md").read_text(encoding="utf-8"))
    cover_info: dict[str, str] = {}
    for line in cover_text.splitlines():
        s = line.strip()
        if s.startswith("|"):
            parts = [p.strip() for p in s.strip("|").split("|")]
            if len(parts) >= 2 and parts[0] not in ("项", "---") and not set(parts[0]) <= {"-"}:
                cover_info[parts[0]] = parts[1]

    # 2. 收集全部 Mermaid 代码块并并发渲染
    raw_chapters: list[tuple[str, str]] = []
    mermaid_jobs: list[tuple[int, str]] = []
    mmd_re = re.compile(r"```mermaid\s*\r?\n(.*?)\r?\n```", flags=re.S)

    for fname in CHAPTERS:
        if fname == "11-参考文献.md":
            raw_chapters.append((fname, ""))
            continue
        text = strip_html_comments((REPORT_DIR / fname).read_text(encoding="utf-8"))
        # 收集 Mermaid 块并替换为占位符
        def _collect(m: re.Match[str]) -> str:
            idx = len(mermaid_jobs) + 1
            mermaid_jobs.append((idx, m.group(1).strip()))
            return f"@@MERMAID_IMG_{idx:03d}@@"

        text = mmd_re.sub(_collect, text)
        raw_chapters.append((fname, text))

    print(f"准备渲染 {len(mermaid_jobs)} 张 Mermaid 图...", flush=True)
    rendered: dict[int, Path] = {}
    with concurrent.futures.ThreadPoolExecutor(max_workers=4) as pool:
        futs = [pool.submit(render_one_mermaid, idx, code, pptr_cfg, mmd_cfg, cfg_sig) for idx, code in mermaid_jobs]
        for fut in concurrent.futures.as_completed(futs):
            idx, png_path = fut.result()
            rendered[idx] = png_path
    print(f"Mermaid 渲染完成：{len(rendered)} / {len(mermaid_jobs)} 张。", flush=True)

    # 对超高纵向流程图自动按纯竖箭头缝隙拆分为（上）（续）两页，并收集所有 Mermaid 图像哈希
    rendered_parts: dict[int, list[Path]] = {}
    mermaid_hashes: set[str] = set()
    split_count = 0
    for idx, png_path in sorted(rendered.items()):
        parts = split_tall_mermaid_if_needed(png_path)
        rendered_parts[idx] = parts
        if len(parts) > 1:
            split_count += 1
        for p in parts:
            mermaid_hashes.add(hashlib.sha256(p.read_bytes()).hexdigest())
    if split_count:
        print(f"超高纵向流程图自动分页拆分：{split_count} 张（拆为上/续两页以放大字号）。", flush=True)

    # 3. 顺序编码替换 [@键]，并规范相对图片路径
    cite_order: list[str] = []
    cite_num: dict[str, int] = {}
    missing_cites: set[str] = set()
    cite_re = re.compile(r"\[@([A-Za-z0-9_:-]+)\]")
    img_re = re.compile(r"!\[([^\]]*)\]\(([^)]+)\)")

    processed_chapters: list[str] = []
    for fname, text in raw_chapters:
        if fname == "11-参考文献.md":
            processed_chapters.append("@@REFERENCES_CHAPTER@@")
            continue

        # 替换引用键
        def _cite(m: re.Match[str]) -> str:
            key = m.group(1)
            if key not in refs_map:
                missing_cites.add(key)
                return f"[{key}]"
            if key not in cite_num:
                cite_order.append(key)
                cite_num[key] = len(cite_order)
            return f"[{cite_num[key]}]"

        text = cite_re.sub(_cite, text)

        # 解析原有图片为绝对路径并校验存在
        def _img(m: re.Match[str], cur_file: str = fname) -> str:
            alt, rel = m.group(1), m.group(2).strip()
            abs_p = (REPORT_DIR / rel).resolve()
            if not abs_p.exists():
                raise FileNotFoundError(f"{cur_file} 引用的图片不存在: {rel} -> {abs_p}")
            return f"![{alt}]({abs_p.as_posix()})"

        text = img_re.sub(_img, text)

        # 替换 Mermaid 占位符为渲染好的 PNG（超高流程图带（上）/（续）图题）
        for idx, parts in rendered_parts.items():
            tok = f"@@MERMAID_IMG_{idx:03d}@@"
            if tok not in text:
                continue
            if len(parts) == 1:
                text = text.replace(tok, f"![]({parts[0].resolve().as_posix()})")
            else:
                cap_pat = re.compile(rf"{re.escape(tok)}\s*\r?\n+(图\s*[0-9A-E]+-[0-9]+[^\r\n]*)")
                m_cap = cap_pat.search(text)
                if m_cap:
                    cap_txt = m_cap.group(1).strip()
                    repl = (
                        f"![]({parts[0].resolve().as_posix()})\n\n"
                        f"{cap_txt}（上）\n\n"
                        f"![]({parts[1].resolve().as_posix()})\n\n"
                        f"{cap_txt}（续）"
                    )
                    text = text[: m_cap.start()] + repl + text[m_cap.end() :]
                else:
                    repl = "\n\n".join(f"![]({p.resolve().as_posix()})" for p in parts)
                    text = text.replace(tok, repl)

        processed_chapters.append(text.strip())

    if missing_cites:
        raise RuntimeError(f"正文出现未在 11-参考文献.md 中定义的引用键: {sorted(missing_cites)}")

    # 构建顺序编码制参考文献章
    unreferenced = [k for k in refs_map if k not in cite_num]
    ref_lines = ["# 参考文献", ""]
    for i, key in enumerate(cite_order, start=1):
        ref_lines.append(f"[{i}] {refs_map[key]}")
        ref_lines.append("")
    if unreferenced:
        print(f"提示：11-参考文献.md 中有 {len(unreferenced)} 条未在正文引用，追加至末尾：{unreferenced}")
        for key in unreferenced:
            i = len(cite_order) + unreferenced.index(key) + 1
            ref_lines.append(f"[{i}] {refs_map[key]}")
            ref_lines.append("")
    for note in ref_tail_notes:
        ref_lines.append(note)
        ref_lines.append("")
    ref_chapter_md = "\n".join(ref_lines).strip()

    combined_md = "\n\n".join(ref_chapter_md if c == "@@REFERENCES_CHAPTER@@" else c for c in processed_chapters) + "\n"
    combined_path = BUILD_DIR / "combined.md"
    combined_path.write_text(combined_md, encoding="utf-8", newline="\n")

    # 4. 生成参考模板并调用 Pandoc 导出 .docx
    ref_docx = BUILD_DIR / "reference.docx"
    build_reference_docx(ref_docx)

    pandoc_cmd = [
        str(PANDOC),
        str(combined_path),
        "-f",
        "markdown+tex_math_dollars+pipe_tables+fenced_code_blocks+backtick_code_blocks-smart-implicit_figures",
        "-t",
        "docx",
        "--standalone",
        f"--reference-doc={ref_docx}",
        "-o",
        str(OUT_DOCX),
    ]
    print("调用 Pandoc 导出 Word...", flush=True)
    proc = subprocess.run(pandoc_cmd, capture_output=True, text=True, encoding="utf-8", errors="replace")
    if proc.returncode != 0:
        raise RuntimeError(f"Pandoc 失败 (rc={proc.returncode}):\n{proc.stderr}\n{proc.stdout}")
    if proc.stderr.strip():
        print("Pandoc 提示:\n" + proc.stderr.strip())

    # 5. python-docx 深度版式精修
    stats = postprocess_docx(OUT_DOCX, cover_info, mermaid_hashes)
    print(
        f"Word 导出完成：{OUT_DOCX}（{OUT_DOCX.stat().st_size / 1024 / 1024:.2f} MB），"
        f"嵌入图片 {stats['images']} 张（Mermaid {len(rendered)} 图 / {sum(len(v) for v in rendered_parts.values())} 片"
        f" + 截图/实验图 {stats['images'] - sum(len(v) for v in rendered_parts.values())}，"
        f"横向 A4 独立页 {stats['landscape']} 页，超高流程图拆分 {split_count} 图），"
        f"三线表 {stats['tables']} 张，表题 {stats['table_caps']} 个，图题 {stats['fig_caps']} 个，"
        f"顺序编码参考文献 {len(cite_order)} 条（未引用 {len(unreferenced)} 条）。",
        flush=True,
    )


if __name__ == "__main__":
    main()
