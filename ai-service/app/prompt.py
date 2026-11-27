"""识别提示词：读仓库根目录 prompts/ 下与 Java 共用的模板，运行时注入分类字典（规划 §4.9、§6.1.2）。"""

from __future__ import annotations

from pathlib import Path

from app.schemas import TypeOption

PROMPT_VERSION = "v1"


def load_template(prompts_dir: Path, version: str = PROMPT_VERSION) -> str:
    path = prompts_dir / f"recognize-{version}.txt"
    if not path.is_file():
        raise FileNotFoundError(f"找不到提示词模板 {path}")
    return path.read_text(encoding="utf-8")


def system_prompt(template: str, taxonomy: list[TypeOption]) -> str:
    """与 Java 的 PromptTemplate.systemPrompt 输出一致：每行“- 编码 名称（例：典型场景）”。"""
    lines = []
    for t in taxonomy:
        example = "" if not t.example or t.example == "—" else f"（例：{t.example}）"
        lines.append(f"- {t.code} {t.name}{example}")
    return template.replace("{{TYPES}}", "\n".join(lines))
