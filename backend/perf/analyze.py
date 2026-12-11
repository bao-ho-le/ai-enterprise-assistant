"""Phân tích kết quả đo hiệu năng: đọc CSV của k6 và perf.log của backend, xuất bảng + hình.

Chạy (trong thư mục backend/):
    python3.13 perf/analyze.py
Đầu vào : perf/results/{baseline,stepped}.csv và .log (thiếu file nào thì bỏ qua phần đó)
Đầu ra  : perf/results/report/report.md + các hình PNG
"""
import csv
import re
import statistics as st
from collections import defaultdict
from pathlib import Path

import matplotlib
matplotlib.use("Agg")
import matplotlib.pyplot as plt

RES = Path(__file__).parent / "results"
OUT = RES / "report"
KINDS = ["DOCUMENT_QA", "GENERAL_CHAT", "GENERATION"]
LEVELS = [1, 5, 10, 15, 20]
# stepped: cửa sổ giữ nguyên số VU (giây tính từ lúc bắt đầu test), khớp stages trong chat.js.
# Bậc 1 VU bỏ 60 s đầu làm warm-up; các đoạn tăng/giảm VU 30 s bị loại.
WINDOWS = {1: (60, 240), 5: (270, 450), 10: (480, 660), 15: (690, 870), 20: (900, 1080)}
# Bảng màu phân loại mặc định đã kiểm định (dataviz palette), dùng theo thứ tự cố định
COLOR = {"DOCUMENT_QA": "#257de0", "GENERAL_CHAT": "#f47230", "GENERATION": "#00b894"}
PART_COLOR = {"LLM": "#257de0", "Embedding": "#f47230", "Backend": "#00b894"}
INK, INK2 = "#191919", "#666666"
# t(0.975, df) cho khoảng tin cậy 95% của trung bình; df > 30 dùng 1.96
T975 = {1: 12.71, 2: 4.30, 3: 3.18, 4: 2.78, 5: 2.57, 6: 2.45, 7: 2.36, 8: 2.31, 9: 2.26, 10: 2.23,
        12: 2.18, 15: 2.13, 20: 2.09, 25: 2.06, 30: 2.04}


def t975(df):
    return next((T975[k] for k in sorted(T975) if k >= df), 1.96)


def pct(xs, p):
    """Percentile kiểu nearest-rank (giống cách đọc phổ biến khi n nhỏ)."""
    xs = sorted(xs)
    return xs[max(0, min(len(xs) - 1, round(p / 100 * len(xs) + 0.5) - 1))] if xs else float("nan")


def read_k6(path):
    """Trả về list request: {rid, kind, name, vus, t, ms, ok}. Mỗi request có đúng 1 dòng latency_ok/failed."""
    rows = []
    with open(path, newline="") as f:
        for r in csv.DictReader(f):
            if r["metric_name"] not in ("latency_ok", "latency_failed"):
                continue
            tags = dict(kv.split("=", 1) for kv in r["extra_tags"].split("&") if kv)
            rows.append({"rid": tags["rid"], "kind": tags["kind"], "name": r["name"], "vus": int(tags["vus"]),
                         "t": int(r["timestamp"]), "ms": float(r["metric_value"]),
                         "ok": r["metric_name"] == "latency_ok"})
    # timestamp của k6 là lúc nhận response; đổi sang thời điểm gửi request, tính từ đầu test
    for x in rows:
        x["t"] -= x["ms"] / 1000
    t0 = min(x["t"] for x in rows)
    for x in rows:
        x["t"] -= t0
    return rows


REQ = re.compile(r"request requestId=(\S+) .*status=(\d+) durationMs=(\d+)")
CALL = re.compile(r"call requestId=(\S+) .*kind=(\w+) status=(\w+) durationMs=(\d+)")


def read_log(path, prefix):
    """Ghép E2E phía server với tổng thời gian gọi mô hình theo requestId (bỏ hậu tố -start)."""
    e2e, model = {}, defaultdict(lambda: {"LLM": 0, "Embedding": 0})
    for line in open(path, encoding="utf-8"):
        if m := CALL.search(line):
            rid, kind, _, ms = m.groups()
            if rid.startswith(prefix):
                model[rid.removesuffix("-start")]["Embedding" if kind == "EMBEDDING" else "LLM"] += int(ms)
        elif m := REQ.search(line):
            rid, status, ms = m.groups()
            if rid.startswith(prefix) and status == "200":
                e2e[rid.removesuffix("-start")] = int(ms)
    out = {}
    for rid, total in e2e.items():
        llm, emb = model[rid]["LLM"], model[rid]["Embedding"]
        out[rid] = {"E2E": total, "LLM": llm, "Embedding": emb, "Backend": total - llm - emb}
    return out


def fmt(x):
    return "—" if x != x else f"{x:,.0f}"


def latency_row(label, reqs):
    ok = [r["ms"] for r in reqs if r["ok"]]
    n, nok = len(reqs), len(ok)
    if nok == 0:
        return f"| {label} | {n} | 0% |" + " — |" * 8
    mean = st.mean(ok)
    ci = t975(nok - 1) * st.stdev(ok) / nok ** 0.5 if nok > 1 else float("nan")
    return (f"| {label} | {n} | {100 * nok / n:.1f}% | {fmt(mean)} ± {fmt(ci)} | {fmt(pct(ok, 50))} | "
            f"{fmt(pct(ok, 90))} | {fmt(pct(ok, 95))} | {fmt(pct(ok, 99))} | {fmt(min(ok))} | {fmt(max(ok))} |")


LAT_HEAD = ("| Loại | n | Thành công | Trung bình ± CI95 (ms) | p50 | p90 | p95 | p99 | min | max |\n"
            "|---|---|---|---|---|---|---|---|---|---|")


def style(ax, title, xlabel, ylabel):
    ax.set_title(title, color=INK, loc="left", fontsize=11)
    ax.set_xlabel(xlabel, color=INK2)
    ax.set_ylabel(ylabel, color=INK2)
    ax.grid(axis="y", color="#e6e6e6", linewidth=0.8)
    ax.set_axisbelow(True)
    for s in ("top", "right"):
        ax.spines[s].set_visible(False)
    for s in ("left", "bottom"):
        ax.spines[s].set_color("#cccccc")
    ax.tick_params(colors=INK2)


def save(fig, name):
    fig.tight_layout()
    fig.savefig(OUT / name, dpi=150)
    plt.close(fig)
    return f"![{name}]({name})"


def stacked(ax, labels, parts):
    bottom = [0] * len(labels)
    for part in ("LLM", "Embedding", "Backend"):
        vals = parts[part]
        ax.bar(labels, vals, bottom=bottom, color=PART_COLOR[part], label=part, width=0.55,
               edgecolor="white", linewidth=2)
        bottom = [b + v for b, v in zip(bottom, vals)]
    ax.legend(frameon=False, labelcolor=INK2)


def baseline_section(md):
    reqs = read_k6(RES / "baseline.csv")
    md.append("## 1. Baseline — Gemini thật, 1 người dùng\n")
    md.append(f"Thời lượng ~{max(r['t'] for r in reqs) / 60:.0f} phút, {len(reqs)} request. "
              "Latency tính trên request thành công; lượt `start` (mở hội thoại) tách riêng.\n")
    md.append("### Bảng A — Thời gian phản hồi đầu-cuối (E2E) theo loại\n")
    md.append(LAT_HEAD)
    for k in KINDS:
        md.append(latency_row(k, [r for r in reqs if r["kind"] == k and r["name"] != "start"]))
    md.append(latency_row("Lượt start (mọi loại)", [r for r in reqs if r["name"] == "start"]))
    md.append(latency_row("**Tất cả**", reqs))
    md.append("\nGhi chú: n < 100 thì p99 (và p95 khi n < 20) thực chất là giá trị lớn nhất, chỉ mang tính tham khảo.\n")

    fig, ax = plt.subplots(figsize=(7, 4))
    for k in KINDS:
        xs = sorted(r["ms"] / 1000 for r in reqs if r["kind"] == k and r["ok"])
        if xs:
            ax.step(xs, [(i + 1) / len(xs) for i in range(len(xs))], where="post", color=COLOR[k],
                    linewidth=2, label=f"{k} (n={len(xs)})")
    ax.axhline(0.95, color=INK2, linewidth=0.8, linestyle="--")
    ax.text(ax.get_xlim()[1], 0.95, " p95", color=INK2, va="center", fontsize=8)
    ax.legend(frameon=False, labelcolor=INK2, loc="lower right")
    style(ax, "Hình 1. Phân phối tích lũy thời gian phản hồi (baseline)", "Thời gian phản hồi (s)",
          "Tỉ lệ request ≤ x")
    md.append(save(fig, "h1_baseline_cdf.png") + "\n")

    if not (RES / "baseline.log").exists():
        return
    parts = read_log(RES / "baseline.log", "baseline-")
    kind_of = {r["rid"]: r["kind"] for r in reqs}
    md.append("### Bảng B — Phân rã thời gian xử lý phía server (trung bình, ms)\n")
    md.append("Backend = E2E phía server − Σ thời gian gọi LLM − Σ thời gian gọi embedding. "
              "Gồm cả lượt start, chỉ request thành công.\n")
    md.append("| Loại | n | E2E server | LLM | Embedding | Backend | % LLM | % Embedding | % Backend |\n"
              "|---|---|---|---|---|---|---|---|---|")
    chart = {"LLM": [], "Embedding": [], "Backend": []}
    labels = []
    for k in KINDS:
        rows = [v for rid, v in parts.items() if kind_of.get(rid) == k]
        if not rows:
            continue
        m = {c: st.mean(r[c] for r in rows) for c in ("E2E", "LLM", "Embedding", "Backend")}
        md.append(f"| {k} | {len(rows)} | {fmt(m['E2E'])} | {fmt(m['LLM'])} | {fmt(m['Embedding'])} | "
                  f"{fmt(m['Backend'])} | {100 * m['LLM'] / m['E2E']:.1f}% | "
                  f"{100 * m['Embedding'] / m['E2E']:.1f}% | {100 * m['Backend'] / m['E2E']:.1f}% |")
        labels.append(k)
        for c in chart:
            chart[c].append(m[c] / 1000)
    md.append("")
    fig, ax = plt.subplots(figsize=(7, 4))
    stacked(ax, labels, chart)
    style(ax, "Hình 2. Phân rã thời gian xử lý theo loại (baseline)", "", "Thời gian trung bình (s)")
    md.append(save(fig, "h2_baseline_breakdown.png") + "\n")


def stepped_section(md):
    reqs = read_k6(RES / "stepped.csv")
    for r in reqs:
        r["level"] = next((v for v, (a, b) in WINDOWS.items() if a <= r["t"] < b), None)
    reqs = [r for r in reqs if r["level"]]
    md.append("## 2. Tải tăng dần — LLM giả (độ trễ = p50 baseline), 1 → 20 người dùng đồng thời\n")
    md.append("Mỗi bậc lấy các request gửi đi trong 3 phút giữ nguyên số VU (bậc 1 VU: phút 1–4, bỏ phút đầu "
              "khởi động); loại các đoạn tăng/giảm VU. Throughput = số request thành công / 180 s. "
              "Lỗi gồm HTTP 500 và timeout 60 s của k6.\n")
    md.append("### Bảng C — Latency, throughput và lỗi theo số người dùng đồng thời\n")
    md.append("| VU | n | Throughput thành công (req/s) | Lỗi | p50 (ms) | p95 (ms) | p99 (ms) | max (ms) |\n"
              "|---|---|---|---|---|---|---|---|")
    series = defaultdict(list)
    for v in LEVELS:
        rs = [r for r in reqs if r["level"] == v]
        if not rs:
            continue
        ok = [r["ms"] for r in rs if r["ok"]]
        a, b = WINDOWS[v]
        thr = len(ok) / (b - a)
        err = 100 * (len(rs) - len(ok)) / len(rs)
        md.append(f"| {v} | {len(rs)} | {thr:.2f} | {err:.1f}% | {fmt(pct(ok, 50))} | {fmt(pct(ok, 95))} | "
                  f"{fmt(pct(ok, 99))} | {fmt(max(ok) if ok else float('nan'))} |")
        for key, val in (("vu", v), ("p50", pct(ok, 50) / 1000), ("p95", pct(ok, 95) / 1000), ("thr", thr)):
            series[key].append(val)
    md.append("")

    fig, ax = plt.subplots(figsize=(7, 4))
    ax.plot(series["vu"], series["p50"], marker="o", markersize=8, linewidth=2, color="#257de0", label="p50")
    ax.plot(series["vu"], series["p95"], marker="o", markersize=8, linewidth=2, color="#f47230", label="p95")
    ax.set_xticks(series["vu"])
    ax.set_ylim(bottom=0)
    ax.legend(frameon=False, labelcolor=INK2)
    style(ax, "Hình 3. Thời gian phản hồi theo số người dùng đồng thời (request thành công)", "Số người dùng đồng thời (VU)",
          "Thời gian phản hồi (s)")
    md.append(save(fig, "h3_latency_vs_vus.png") + "\n")

    fig, ax = plt.subplots(figsize=(7, 4))
    ax.plot(series["vu"], series["thr"], marker="o", markersize=8, linewidth=2, color="#257de0")
    ax.set_xticks(series["vu"])
    ax.set_ylim(bottom=0)
    style(ax, "Hình 4. Throughput theo số người dùng đồng thời", "Số người dùng đồng thời (VU)",
          "Request thành công / giây")
    md.append(save(fig, "h4_throughput_vs_vus.png") + "\n")

    if not (RES / "stepped.log").exists():
        return
    parts = read_log(RES / "stepped.log", "stepped-")
    vus_of = {r["rid"]: r["level"] for r in reqs}
    md.append("### Bảng D — Phân rã thời gian phía server theo số VU (trung bình, ms)\n")
    md.append("LLM/embedding giả có độ trễ cố định, nên phần tăng thêm khi tải cao nằm ở Backend "
              "(chờ connection pool, thread, DB, Qdrant).\n")
    md.append("| VU | n | E2E server | LLM | Embedding | Backend | p95 Backend |\n|---|---|---|---|---|---|---|")
    chart = {"LLM": [], "Embedding": [], "Backend": []}
    labels = []
    for v in LEVELS:
        rows = [p for rid, p in parts.items() if vus_of.get(rid) == v]
        if not rows:
            continue
        m = {c: st.mean(r[c] for r in rows) for c in ("E2E", "LLM", "Embedding", "Backend")}
        md.append(f"| {v} | {len(rows)} | {fmt(m['E2E'])} | {fmt(m['LLM'])} | {fmt(m['Embedding'])} | "
                  f"{fmt(m['Backend'])} | {fmt(pct([r['Backend'] for r in rows], 95))} |")
        labels.append(str(v))
        for c in chart:
            chart[c].append(m[c] / 1000)
    md.append("")
    fig, ax = plt.subplots(figsize=(7, 4))
    stacked(ax, labels, chart)
    style(ax, "Hình 5. Phân rã thời gian xử lý theo số người dùng đồng thời", "Số người dùng đồng thời (VU)",
          "Thời gian trung bình (s)")
    md.append(save(fig, "h5_breakdown_vs_vus.png") + "\n")


def main():
    OUT.mkdir(parents=True, exist_ok=True)
    plt.rcParams.update({"font.family": "Arial Unicode MS", "axes.unicode_minus": False})
    md = ["# Kết quả đo hiệu năng\n"]
    if (RES / "baseline.csv").exists():
        baseline_section(md)
    if (RES / "stepped.csv").exists():
        stepped_section(md)
    (OUT / "report.md").write_text("\n".join(md), encoding="utf-8")
    print(f"Đã ghi {OUT / 'report.md'}")


if __name__ == "__main__":
    main()
