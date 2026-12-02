#!/usr/bin/env python3
"""
Measure how fast and how well each ChatGPT-plan model does the polished
translation (精修翻译), the step that runs after every finished sentence.

  .venv/bin/python scripts/bench_translate.py            # all models
  .venv/bin/python scripts/bench_translate.py gpt-6-luna gpt-6.1-terra

Each model translates the same sentences (English → Chinese and Chinese →
English), ROUNDS times each. Reports the median time to the first word and to
the full translation, then every model's translations for a quality check.
Results also go to runtime/bench_translate.txt.
"""
from __future__ import annotations

import statistics
import sys
import time
from pathlib import Path

ROOT = Path(__file__).resolve().parents[1]
sys.path.insert(0, str(ROOT))

from server import chatgpt_plan as cp  # noqa: E402
from server.suggest import build_polish_text, polish_instructions  # noqa: E402

SETTING = "Supermarket job in Canada: supervisor, coworkers, customers, aisles, shifts, breaks"
SENTENCES = [  # (source, target, text) — realistic captions, small recognition errors included
    ("en", "zh", "Could you move these products to aisle five before your break?"),
    ("en", "zh", "The garlic and green onions are on sale until Sunday, but we're out of the big bags."),
    ("en", "zh", "If a customer wants a refund without a receipt, call the supervisor on duty first."),
    ("en", "zh", "Your shift next week is Tuesday to Saturday, eight thirty to five, with a half hour unpaid break."),
    ("zh", "en", "我今天可以加班到六点半，但明天要早点走，下午四点要去接孩子。"),
    ("zh", "en", "冷柜里的牛奶快过期了，要不要打折处理？"),
]
ROUNDS = 2
OUT = ROOT / "runtime" / "bench_translate.txt"
lines_out: list[str] = []


def log(s: str = "") -> None:
    print(s, flush=True)
    lines_out.append(s)


def translate(model: str, source: str, target: str, text: str) -> tuple[float, float, str]:
    user_text = build_polish_text(SETTING, [], [], text)
    t0 = time.perf_counter()
    first = None
    out = ""
    for delta in cp.stream_text(model=model, instructions=polish_instructions(source, target), user_text=user_text):
        if first is None and delta.strip():
            first = time.perf_counter() - t0
        out += delta
    total = time.perf_counter() - t0
    return (first if first is not None else total), total, out.strip()


def main(argv: list[str]) -> int:
    models = argv or [m["slug"] for m in cp.list_models()]
    log(f"EasyTalk 精修翻译速度测试 {time.strftime('%Y-%m-%d %H:%M')}，"
        f"{len(SENTENCES)} 句 × {ROUNDS} 轮，取中位数")
    log("")
    results = []
    outputs: dict[str, list[str]] = {}
    for model in models:
        firsts, totals, err = [], [], None
        outs: list[str] = []
        for r in range(ROUNDS):
            for src, tgt, text in SENTENCES:
                try:
                    f, t, out = translate(model, src, tgt, text)
                except cp.ChatGPTPlanError as exc:
                    err = str(exc)[:120]
                    break
                firsts.append(f)
                totals.append(t)
                if r == 0:
                    outs.append(out)
            if err:
                break
        if err:
            log(f"  {model:<16} 失败：{err}")
            continue
        f, t = statistics.median(firsts), statistics.median(totals)
        slow = max(totals)
        results.append((t, f, slow, model))
        outputs[model] = outs
        log(f"  {model:<16} 出第一个字 {f:5.2f}s   整句译完 {t:5.2f}s   最慢一句 {slow:5.2f}s")
    if not results:
        log("没有可用模型。")
        return 1
    results.sort()
    log("")
    log("按整句译完排序（越快，精修翻译越早替换掉快速翻译）：")
    for i, (t, f, slow, model) in enumerate(results, 1):
        log(f"  {i}. {model:<16} {t:5.2f}s")
    log("")
    log("各模型译文（看质量）：")
    for i, (src, tgt, text) in enumerate(SENTENCES):
        log(f"\n[{i + 1}] {text}")
        for _, _, _, model in results:
            log(f"    {model:<16} {outputs[model][i]}")
    best = results[0][3]
    log("")
    log(f"最快：{best}")
    log(f"网页版设为默认：.venv/bin/python scripts/chatgpt_signin.py use {best}")
    OUT.parent.mkdir(parents=True, exist_ok=True)
    OUT.write_text("\n".join(lines_out) + "\n", encoding="utf-8")
    return 0


if __name__ == "__main__":
    try:
        raise SystemExit(main(sys.argv[1:]))
    except cp.ChatGPTPlanError as exc:
        print(f"失败：{exc}", file=sys.stderr)
        raise SystemExit(1)
