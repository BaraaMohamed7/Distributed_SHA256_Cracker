"""Turn physical demo logs and a results manifest into a two-page PDF."""

import argparse
from io import BytesIO
import json
from math import isfinite
from pathlib import Path
import re
from statistics import median
from xml.sax.saxutils import escape

from reportlab.lib import colors
from reportlab.lib.pagesizes import A4
from reportlab.lib.styles import ParagraphStyle
from reportlab.platypus import Flowable, PageBreak, Paragraph, SimpleDocTemplate, Spacer, Table, TableStyle


STAMP = re.compile(r"^\S+\s+\+([\d.]+)s\s+(.*)$")
ASSIGN = re.compile(r"Worker (\d+) assigned \[(\d+), (\d+)\), attempt=(\d+)")
REQUEUE = re.compile(r"Worker (\d+) lost \((.*?)\)\. Requeued \[(\d+), (\d+)\), attempt=(\d+)")
INK = colors.HexColor("#14283c")
TEAL = colors.HexColor("#007e71")
MUTED = colors.HexColor("#4c6172")
LINE = colors.HexColor("#e2eaef")
WIDTH = A4[0] - 86


def log_entries(root, name):
    return [(float(match[1]), match[2]) for line in (root / name).read_text(encoding="utf-8").splitlines()
            if (match := STAMP.fullmatch(line))]


def device_row(root, item):
    fields = ("cpu", "cores", "ram", "os", "java", "link")
    measured = {}
    if item.get("log"):
        for _, line in log_entries(root, item["log"]):
            if line.startswith("HARDWARE "):
                measured = json.loads(line.removeprefix("HARDWARE "))
                break
    values = {field: str(item.get(field) or measured.get(field) or "-") for field in fields}
    return [f"{item['id']} / {item['role']}", " / ".join(values[field] for field in fields[:3]),
            " / ".join(values[field] for field in fields[3:])]


def trials(root, logs, total, chunk, workers=None):
    if len(set(logs)) != len(logs):
        raise ValueError("use each trial log once per configuration")
    times, counts = [], []
    for name in logs:
        entries = log_entries(root, name)
        messages = [message for _, message in entries]
        samples = [float(line.split("=")[1]) / 1000 for line in messages if line.startswith("EXHAUSTION_MS=")]
        assigned = [tuple(map(int, match.groups())) for line in messages if (match := ASSIGN.fullmatch(line))]
        if (len(samples) != 1 or not isfinite(samples[0]) or samples[0] <= 0 or "status=NOT_FOUND" not in messages
                or not messages or messages[-1] != "PROCESS_EXIT=0"
                or any(REQUEUE.fullmatch(line) for line in messages)):
            raise ValueError(f"{name}: use a clean exhaustion trial with EXHAUSTION_MS and PROCESS_EXIT=0")
        ranges = sorted((start, end) for _, start, end, _ in assigned)
        expected_count = (total + chunk - 1) // chunk
        if len(ranges) != expected_count or any(
                pair != (index * chunk, min((index + 1) * chunk, total)) for index, pair in enumerate(ranges)):
            raise ValueError(f"{name}: assignments do not cover the declared workload and chunk size")
        if workers is not None and len({worker for worker, *_ in assigned}) != workers:
            raise ValueError(f"{name}: {workers} Workers should receive assignments")
        times.append(samples[0])
        counts.append(len(ranges))
    return times, counts


def observed_exhaustion(root, names):
    rows = []
    for name in names:
        messages = [line for _, line in log_entries(root, name)]
        times = [float(line.split("=", 1)[1]) for line in messages if line.startswith("EXHAUSTION_MS=")]
        assignments = [tuple(map(int, match.groups())) for line in messages if (match := ASSIGN.fullmatch(line))]
        ranges = sorted({(start, end) for _, start, end, _ in assignments})
        if (len(times) != 1 or not isfinite(times[0]) or times[0] <= 0 or "status=NOT_FOUND" not in messages
                or not ranges or ranges[0][0] != 0
                or any(left[1] != right[0] for left, right in zip(ranges, ranges[1:]))):
            raise ValueError(f"{name}: expected one completed exhaustion with contiguous assigned ranges")
        chunk = max(end - start for start, end in ranges)
        sessions = len({worker for worker, *_ in assignments})
        retries = sum(bool(REQUEUE.fullmatch(line)) for line in messages)
        rows.append([Path(name).name, f"{ranges[-1][1]:,}", f"{chunk:,}", f"{times[0] / 1000:.3f} s",
                     f"{sessions} / {retries}"])
    return rows


def local_measurements(root, local, candidates, chunk):
    name = local.get("blackbox_results")
    if not name:
        one, _ = trials(root, local["one_thread_logs"], candidates, chunk, 1)
        all_cores, _ = trials(root, local["all_core_logs"], candidates, chunk, 1)
        return one, all_cores, local.get("all_threads"), ""
    if local.get("one_thread_logs") or local.get("all_core_logs"):
        raise ValueError("choose black-box results or Coordinator trial logs for the local comparison")
    report = json.loads((root / name).read_text(encoding="utf-8"))
    benchmark = report["measurements"]["throughput"]
    one = benchmark["seconds"]["one_thread"]
    all_cores = benchmark["seconds"]["default_cores"]
    if (not report.get("successful") or not one or not all_cores
            or any(not isfinite(sample) or sample <= 0 for sample in (*one, *all_cores))):
        raise ValueError(f"{name}: expected positive measurements from a passing local benchmark")
    detected = re.search(r"Worker threads: (\d+)", benchmark.get("thread_detection") or "")
    revision = report.get("revision")
    build = f" at {revision[:7]}" if revision else ""
    source = (f"Recorded loopback benchmark{build}. {benchmark['candidates_per_sample']:,} candidates per trial, "
              f"assignment to result. Evidence {Path(name).name}.")
    threads = detected[1] if detected else local.get("all_threads")
    return one, all_cores, threads, source


def recovery_summary(root, case):
    if not case.get("log"):
        return "Pending physical recovery run."
    entries = log_entries(root, case["log"])
    for index, (requeue_time, line) in enumerate(entries):
        if match := REQUEUE.fullmatch(line):
            worker, cause, start, end, attempt = match.groups()
            old = next((assignment[4] for _, message in reversed(entries[:index])
                        if (assignment := ASSIGN.fullmatch(message))
                        and assignment.groups()[:3] == (worker, start, end)), None)
            if old is None or old == attempt:
                continue
            for now, message in entries[index + 1:]:
                assignment = ASSIGN.fullmatch(message)
                if assignment and assignment.groups()[1:] == (start, end, attempt) and assignment[1] != worker:
                    failure_ms = case.get("fault_to_requeue_ms")
                    observed = (f"Fault to requeue {failure_ms:g} ms." if failure_ms is not None
                                else "Fault-to-requeue time pending.")
                    outcome = next((msg for _, msg in reversed(entries)
                                    if msg.startswith(("status=", "match="))), "Final result pending")
                    return (f"{case.get('method') or cause}. Range [{start}, {end}) moved from W{worker} "
                            f"attempt {old} to W{assignment[1]} attempt {attempt}. "
                            f"Requeue to retry {(now - requeue_time) * 1000:.0f} ms. {observed} {outcome}. "
                            f"Evidence {Path(case['log']).name}.")
    return "The supplied log does not contain an original assignment and matching retry on another Worker."


def cancellation_summary(root, case):
    if not case.get("coordinator_log"):
        return "Pending physical cancellation run."
    messages = "\n".join(line for _, line in log_entries(root, case["coordinator_log"]))
    sent = re.search(r"ABORT sent to (\d+) worker", messages)
    tcp = re.search(r"Workers disconnected ([\d.]+) ms after ABORT", messages)
    if not sent:
        return "The supplied run did not show an ABORT to an active Worker. Repeat with overlapping assignments."
    worker_logs = case.get("worker_logs", [])
    if len(set(worker_logs)) != len(worker_logs):
        raise ValueError("use distinct Worker logs for cancellation")
    exited_workers = set()
    for name in worker_logs:
        lines = [line for _, line in log_entries(root, name)]
        if lines and lines[-1] == "PROCESS_EXIT=0":
            exited_workers.update(match[1] for line in lines
                                  if (match := re.fullmatch(r"Worker (\d+): stopped after ABORT", line)))
    exits = len(exited_workers)
    sent_count = int(sent[1])
    tcp_time = f"{tcp[1]} ms" if tcp else "pending"
    elapsed = case.get("latest_process_exit_ms")
    if elapsed is None:
        timing = "Match-to-process-exit timing pending."
    else:
        if not isfinite(elapsed) or elapsed < 0:
            raise ValueError("latest_process_exit_ms must be a finite, nonnegative number")
        origin = case.get("timing_origin")
        if origin not in ("match", "upper_bound", "proxy"):
            raise ValueError("cancellation timing_origin must be match, upper_bound, or proxy")
        label = {"match": "Match-to-exit", "upper_bound": "Conservative upper bound",
                 "proxy": "Observed proxy to exit"}[origin]
        verdict = "Inconclusive for the one-second requirement."
        if exits == sent_count and origin == "match":
            verdict = "Within one second." if elapsed <= 1000 else "Exceeded one second."
        if exits == sent_count and origin == "upper_bound" and elapsed <= 1000:
            verdict = "Within one second."
        timing = f"{label} {elapsed:g} ms. {verdict}"
    role = "Worker" if sent_count == 1 else "Workers"
    return (f"ABORT sent to {sent_count} {role}. Successful ABORT exits in logs {exits}/{sent_count}. "
            f"TCP closure {tcp_time}. {timing} Evidence {Path(case['coordinator_log']).name}.")


def paragraph(value, size=9, bold=False, color=INK):
    return Paragraph(escape(str(value)).replace("\n", "<br/>"), ParagraphStyle(
        "report", fontName="Helvetica-Bold" if bold else "Helvetica", fontSize=size, leading=size + 4,
        textColor=color, splitLongWords=True))


def table(head, rows, widths):
    cells = [[paragraph(str(value), 8, row_index == 0) for value in row]
             for row_index, row in enumerate([head, *rows])]
    result = Table(cells, colWidths=widths, hAlign="LEFT")
    result.setStyle(TableStyle([
        ("BACKGROUND", (0, 0), (-1, 0), LINE),
        ("ROWBACKGROUNDS", (0, 1), (-1, -1), [colors.white, colors.HexColor("#f6f9fa")]),
        ("VALIGN", (0, 0), (-1, -1), "TOP"),
        ("TOPPADDING", (0, 0), (-1, -1), 4), ("BOTTOMPADDING", (0, 0), (-1, -1), 4),
    ]))
    return result


class SpeedupBars(Flowable):
    def __init__(self, values):
        super().__init__()
        self.values = values
        self.width = WIDTH
        self.height = 18 * len(values) + 8

    def draw(self):
        chart = self.canv
        maximum = max((speed for _, speed in self.values if speed is not None), default=1)
        for index, (label, speed) in enumerate(self.values):
            y = self.height - 18 * (index + 1)
            chart.setFont("Helvetica", 9)
            chart.setFillColor(INK)
            chart.drawString(0, y + 2, label)
            if speed is not None:
                length = 296 * speed / maximum
                chart.setFillColor(TEAL)
                chart.roundRect(85, y, length, 11, 3, stroke=0, fill=1)
                chart.setFillColor(INK)
                chart.drawString(93 + length, y + 2, f"{speed:.2f}x")
            else:
                chart.drawString(85, y + 2, "Pending")


def format_trials(values):
    return f"{median(values):.3f} s (n={len(values)})" if values else "Pending"


def render(config, root):
    candidates = config["candidates"]
    chunk = config["scaling_chunk_size"]
    if not (isinstance(candidates, int) and isinstance(chunk, int) and candidates > 0 and chunk > 0):
        raise ValueError("candidates and scaling_chunk_size must be positive integers")
    hardware = config["hardware"]
    devices = {item["id"] for item in hardware}
    if len(devices) != len(hardware):
        raise ValueError("hardware device IDs must be unique")
    local = config["local"]
    if local["device"] not in devices:
        raise ValueError("list the local benchmark device in hardware")
    one, all_cores, threads, local_source = local_measurements(root, local, candidates, chunk)
    local_speed = f"{median(one) / median(all_cores):.2f}x" if one and all_cores else "Pending"
    groups = sorted(config["scaling"], key=lambda group: len(group["devices"]))
    if len({len(group["devices"]) for group in groups}) != len(groups):
        raise ValueError("use one scaling group per device count")
    results = []
    for group in groups:
        ids = group["devices"]
        if len(set(ids)) != len(ids) or not ids or not set(ids) <= devices:
            raise ValueError("each scaling group must use distinct IDs listed in hardware")
        samples, _ = trials(root, group["logs"], candidates, chunk, max(1, len(ids) - 1))
        results.append((ids, samples))
    baseline = next((median(samples) for ids, samples in results if len(ids) == 1 and samples), None)
    bars = [(f"{len(ids)} device" + ("s" if len(ids) != 1 else ""),
             baseline / median(samples) if baseline and samples else None) for ids, samples in results]
    chunk_rows = []
    measured_chunks = []
    for item in sorted(config["chunks"], key=lambda row: row["size"]):
        size = item["size"]
        if not isinstance(size, int) or size <= 0:
            raise ValueError("chunk sizes must be positive integers")
        samples, counts = trials(root, item["logs"], candidates, size, config.get("chunk_workers"))
        tail = item.get("tail_ms")
        chunk_rows.append([f"{size:,}", format_trials(samples), f"{counts[0]:,}" if counts else "-",
                           f"{tail:g} ms" if tail is not None else "Pending"])
        if samples:
            measured_chunks.append((median(samples), size, counts[0]))
    if len(measured_chunks) >= 2:
        seconds, size, dispatches = min(measured_chunks)
        comparison = f"Fastest measured median {seconds:.3f} s with chunk size {size:,} and {dispatches:,} assignments."
    else:
        comparison = "Measured chunk-size comparison pending."
    observed = observed_exhaustion(root, config.get("observed_exhaustion_logs", []))

    def section(title, *items):
        story.extend([Spacer(1, 13), paragraph(title, 12, True), Spacer(1, 5), *items])

    story = [paragraph("Distributed SHA-256 Cracker", 22, True),
             paragraph(config["team"] + "  |  " + config["environment"], 10, color=MUTED)]
    section("Hardware and runtime", table(["ID / role", "CPU / cores / RAM", "OS / Java / link"],
            [device_row(root, item) for item in hardware], [95, 205, WIDTH - 300]))
    section("Single-device parallelism", paragraph(
        f"{local['device']}. One thread {format_trials(one)}. All cores ({threads or 'pending'} threads) "
        f"{format_trials(all_cores)}. Speedup {local_speed}." + (f" {local_source}" if local_source else "")))
    section("Physical cluster speedup",
            paragraph(f"Same {candidates:,} candidates and {chunk:,} per chunk. Median from first assignment to NOT_FOUND.", 8),
            Spacer(1, 5),
            table(["Devices", "Workers", "Median time"],
                  [[", ".join(ids), max(1, len(ids) - 1), format_trials(samples)] for ids, samples in results],
                  [WIDTH - 220, 65, 155]),
            Spacer(1, 6), SpeedupBars(bars),
            paragraph("Speedup uses the one-device median as baseline. Aim for at least three trials per configuration.", 8, color=MUTED))
    if observed:
        section("Recorded dashboard runs",
                table(["Coordinator log", "Candidates", "Chunk size", "Elapsed", "Sessions / retries"], observed,
                      [116, 105, 89, 77, WIDTH - 387]), Spacer(1, 5),
                paragraph("Elapsed starts at the first assignment and includes waits and retries. A session is a "
                          "logical Worker ID. These logs leave the physical device counts unverified.", 8, color=MUTED))
    story.extend([PageBreak(), paragraph("Scheduling and fault handling", 22, True)])
    section("Chunk size tradeoff",
            table(["Chunk size", "Median time", "Assignments", "Tail delay"], chunk_rows,
                  [100, 135, 110, WIDTH - 345]), Spacer(1, 5),
            paragraph("Smaller chunks require more dispatches and can rebalance sooner. Larger chunks reduce handoffs "
                      "but can leave the final range with a slower Worker. Tail delay uses a separate observation."),
            Spacer(1, 4), paragraph(comparison + (" " + config["chunk_observation"] if config.get("chunk_observation") else "")))
    section("Worker loss and recovery",
            paragraph("The Coordinator watches heartbeats and a fixed chunk lease. On loss it reissues the same range "
                      "with a new attempt ID. Outdated results cannot complete a reassigned range."),
            Spacer(1, 4), paragraph(recovery_summary(root, config.get("fault", {}))))
    section("Global cancellation",
            paragraph("A verified match triggers ABORT for active Workers. Their listener sets a cancellation flag "
                      "that search threads check while computing."),
            Spacer(1, 4), paragraph(cancellation_summary(root, config.get("cancellation", {}))))
    if config.get("cancellation", {}).get("scope"):
        story.extend([Spacer(1, 4), paragraph(config["cancellation"]["scope"], 8, color=MUTED)])

    def footer(canvas, document):
        canvas.setStrokeColor(LINE)
        canvas.line(43, 40, A4[0] - 43, 40)
        canvas.setFont("Helvetica", 8)
        canvas.setFillColor(MUTED)
        canvas.drawString(43, 26, "Distributed Systems Project")
        canvas.drawRightString(A4[0] - 43, 26, f"{document.page} / 2")

    pdf = BytesIO()
    document = SimpleDocTemplate(pdf, pagesize=A4, leftMargin=37, rightMargin=37, topMargin=42, bottomMargin=52,
                                 title="Distributed SHA-256 Cracker", author=config["team"])
    document.build(story, onFirstPage=footer, onLaterPages=footer)
    if document.page != 2:
        raise ValueError("report must fit two pages. Shorten hardware descriptions or the measurement notes")
    return pdf.getvalue()


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("manifest", type=Path)
    parser.add_argument("output", type=Path)
    args = parser.parse_args()
    try:
        config = json.loads(args.manifest.read_text(encoding="utf-8"))
        pdf = render(config, args.manifest.parent)
        args.output.parent.mkdir(parents=True, exist_ok=True)
        with args.output.open("xb") as output:
            output.write(pdf)
    except (OSError, TypeError, ValueError, KeyError) as error:
        parser.error(str(error))
    print(f"Created {args.output}")


if __name__ == "__main__":
    main()
