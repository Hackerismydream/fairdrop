"""第 12 章的两张压测对比图，从 bench/results 下的 summary.json 画，不手抄数字。

用法（在仓库根目录）：
    uv run --with matplotlib python course/figures/src/bench_charts.py

输出到 course/figures/：
    12-bench.png、12-bench-m.png            主压测：两种模式在并发 50 / 200 / 500 下的 QPS 和 P99，每格一轮 10 万人
    12-c200-compare.png、12-c200-compare-m.png  并发 200 的四组对比：一次主压测加三次切主演练的主轮

配色见 course/notes/figures.md：BROKER_CONFIRM 用强调色 #2b7de9，对照组用灰 #B0AEA5，底色 #FAF9F5。
"""
import json
import logging
import pathlib

import matplotlib

matplotlib.use("Agg")
import matplotlib.pyplot as plt  # noqa: E402
from matplotlib import font_manager  # noqa: E402

ROOT = pathlib.Path(__file__).resolve().parents[3]
RESULTS = ROOT / "bench" / "results"
OUT = ROOT / "course" / "figures"

BG = "#FAF9F5"
INK = "#141413"
GRAY = "#B0AEA5"
ACCENT = "#2b7de9"

# 中文字体按名字找系统里装的，不写字体文件的路径；只有细体时 matplotlib 会提示字重，不影响出图
logging.getLogger("matplotlib.font_manager").setLevel(logging.ERROR)
_installed = {f.name for f in font_manager.fontManager.ttflist}
for cand in ["Hiragino Sans GB", "Heiti SC", "STHeiti", "Noto Sans CJK SC", "Microsoft YaHei"]:
    if cand in _installed:
        plt.rcParams["font.family"] = cand
        break
plt.rcParams.update({
    "figure.facecolor": BG, "axes.facecolor": BG, "savefig.facecolor": BG,
    "axes.edgecolor": INK, "axes.labelcolor": INK, "text.color": INK,
    "xtick.color": INK, "ytick.color": INK, "axes.spines.top": False, "axes.spines.right": False,
    "axes.grid": True, "axes.grid.axis": "y", "grid.color": GRAY, "grid.linestyle": "--", "grid.linewidth": 0.6,
    "axes.axisbelow": True,
})

MODES = [("broker-confirm", "BROKER_CONFIRM", ACCENT), ("redis-stream", "对照组 REDIS_STREAM", GRAY)]


def load(name):
    s = json.loads((RESULTS / name / "summary.json").read_text(encoding="utf-8"))
    return s["main"]["qps"], s["main"]["latencyMs"]["p99"], s["concurrency"], s["users"]


def bars(ax, groups, series, ylabel, title, decimals):
    """groups: x 轴标签；series: [(图例, 颜色, [值...])]"""
    n = len(series)
    width = 0.8 / n
    for k, (label, color, values) in enumerate(series):
        xs = [i + (k - (n - 1) / 2) * width for i in range(len(groups))]
        rects = ax.bar(xs, values, width * 0.92, color=color, label=label)
        for r, v in zip(rects, values):
            ax.annotate(f"{v:.{decimals}f}", (r.get_x() + r.get_width() / 2, r.get_height()), xytext=(0, 3),
                        textcoords="offset points", ha="center", va="bottom", fontsize=10)
    ax.set_xticks(range(len(groups)), groups)
    ax.set_ylabel(ylabel)
    ax.set_title(title, loc="left", fontsize=13)
    ax.margins(y=0.15)


def main_bench():
    conc = [("low-c50", 50), ("c200", 200), ("c500", 500)]
    data = {}
    for prefix, _, _ in MODES:
        data[prefix] = []
        for suffix, c in conc:
            qps, p99, cc, users = load(f"{prefix}-{suffix}")
            assert cc == c and users == 100000, (prefix, suffix, cc, users)
            data[prefix].append((qps, p99))
    groups = [f"并发 {c}" for _, c in conc]
    for name, shape, size in [("12-bench.png", (1, 2), (12, 4.6)), ("12-bench-m.png", (2, 1), (6.4, 9.2))]:
        fig, axes = plt.subplots(*shape, figsize=size)
        bars(axes[0], groups, [(lab, col, [q for q, _ in data[p]]) for p, lab, col in MODES], "QPS", "吞吐（QPS）", 0)
        bars(axes[1], groups, [(lab, col, [l for _, l in data[p]]) for p, lab, col in MODES], "毫秒", "P99 延迟（ms）", 1)
        handles, labels = axes[0].get_legend_handles_labels()
        fig.legend(handles, labels, loc="upper center", ncol=2, frameon=False, fontsize=11)
        fig.tight_layout(rect=(0, 0, 1, 0.93 if shape == (1, 2) else 0.955))
        fig.savefig(OUT / name, dpi=150)
        plt.close(fig)
        print("wrote", name)


def c200_compare():
    pairs = [("压测", "broker-confirm-c200", "redis-stream-c200")] + [
        (f"演练 {i}", f"broker-confirm-drill-run{i}", f"redis-stream-drill-run{i}") for i in (1, 2, 3)]
    qps = {p: [] for p, _, _ in MODES}
    p99 = {p: [] for p, _, _ in MODES}
    for _, bc, rs in pairs:
        for prefix, run in (("broker-confirm", bc), ("redis-stream", rs)):
            q, l, cc, users = load(run)
            assert cc == 200 and users == 100000, (run, cc, users)
            qps[prefix].append(q)
            p99[prefix].append(l)
    groups = [g for g, _, _ in pairs]
    for name, shape, size in [("12-c200-compare.png", (1, 2), (12, 4.6)), ("12-c200-compare-m.png", (2, 1), (6.4, 9.2))]:
        fig, axes = plt.subplots(*shape, figsize=size)
        bars(axes[0], groups, [(lab, col, qps[p]) for p, lab, col in MODES], "QPS", "并发 200 的吞吐（QPS）", 0)
        bars(axes[1], groups, [(lab, col, p99[p]) for p, lab, col in MODES], "毫秒", "并发 200 的 P99 延迟（ms）", 1)
        handles, labels = axes[0].get_legend_handles_labels()
        fig.legend(handles, labels, loc="upper center", ncol=2, frameon=False, fontsize=11)
        fig.tight_layout(rect=(0, 0, 1, 0.93 if shape == (1, 2) else 0.955))
        fig.savefig(OUT / name, dpi=150)
        plt.close(fig)
        print("wrote", name)
    for i, g in enumerate(groups):
        bc, rs = qps["broker-confirm"][i], qps["redis-stream"][i]
        print(f"{g}: 吞吐低 {(1 - bc / rs) * 100:.1f}%  P99 多 {p99['broker-confirm'][i] - p99['redis-stream'][i]:.1f}ms")


if __name__ == "__main__":
    main_bench()
    c200_compare()
