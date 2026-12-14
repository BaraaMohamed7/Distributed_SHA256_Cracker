"""Build, run, and collect course measurements from this checkout."""

import argparse
import json
from pathlib import Path
import re
import subprocess
import sys
from tempfile import TemporaryDirectory
import time


ROOT = Path(__file__).resolve().parents[1]
ALPHABET = "abcdefghijklmnopqrstuvwxyz0123456789"
EXHAUSTION = "0" * 64
ABORT_FIXTURE = "792e243d1daac1259afc4f61f619d520f37e220c3c0883d65c1559bce7fc832b"
BASE_CHUNK = 1_000_000
TIMED_CASES = {
    "scale-2": ("scale-2-devices", BASE_CHUNK),
    "scale-3": ("scale-3-devices", BASE_CHUNK),
    "scale-4": ("scale-4-devices", BASE_CHUNK),
    "small": ("chunk-100000", 100_000),
    "large": ("chunk-4000000", 4_000_000),
}
CASES = (*TIMED_CASES, "smoke", "fault", "abort")


def build(output):
    output.mkdir(parents=True, exist_ok=True)
    sources = sorted((ROOT / "src").rglob("*.java"))
    with TemporaryDirectory(dir=output) as folder:
        work = Path(folder)
        classes = work / "classes"
        classes.mkdir()
        arguments = work / "sources.txt"
        arguments.write_text("\n".join(f'"{source.relative_to(ROOT).as_posix()}"' for source in sources),
                             encoding="utf-8")
        subprocess.run(["javac", "--release", "17", "-encoding", "UTF-8", "-d", str(classes), "@" + str(arguments)],
                       cwd=ROOT, check=True)
        archive = work / "team.jar"
        subprocess.run(["jar", "--create", "--file", str(archive), "-C", str(classes), "."], check=True)
        archive.replace(output / "team.jar")
    print(f"Built {output / 'team.jar'}", flush=True)


def log_command(output, label, *java_args, timeout=None):
    archive = output / "team.jar"
    if not archive.is_file():
        raise ValueError("run the build command first on this device")
    path = output / f"{label}.log"
    if path.exists():
        raise ValueError(f"{path.name} already exists; choose a fresh trial number or output directory")
    options = ["--timeout", str(timeout)] if timeout is not None else []
    return [sys.executable, str(ROOT / "docs/demo_timer.py"), *options, str(path), "java",
            "-cp", str(archive), *java_args]


def configured(port, chunk=BASE_CHUNK, digest=EXHAUSTION, alphabet=ALPHABET, length=5, dashboard=False):
    args = ["CoordinatorMain", str(port), digest, alphabet, str(length), str(chunk)]
    return args + (["--web-dashboard"] if dashboard else [])


def wait_for_port(process, log):
    until = time.monotonic() + 15
    while time.monotonic() < until and process.poll() is None:
        if log.exists() and (match := re.search(r"listening on TCP port (\d+)", log.read_text(encoding="utf-8"))):
            return match[1]
        time.sleep(0.05)
    raise RuntimeError(f"Coordinator did not start. See {log}")


def local_trials(output, count, timeout):
    build(output)
    for trial in range(1, count + 1):
        order = ("one", "all") if trial % 2 else ("all", "one")
        for setting in order:
            prefix = "local-1-thread" if setting == "one" else "scale-1-devices"
            label = f"{prefix}-r{trial}"
            path = output / f"{label}-C.log"
            processes = [subprocess.Popen(log_command(output, f"{label}-C", *configured(0), timeout=timeout),
                                          stdout=subprocess.DEVNULL)]
            try:
                port = wait_for_port(processes[0], path)
                threads = ["1"] if setting == "one" else []
                command = log_command(output, f"{label}-W-local", "WorkerMain", "127.0.0.1", port, *threads, timeout=timeout)
                processes.append(subprocess.Popen(command, stdout=subprocess.DEVNULL))
                if any(process.wait(timeout=timeout + 20) != 0 for process in processes):
                    raise RuntimeError(f"Trial failed. See {path}")
                result = re.search(r"EXHAUSTION_MS=[\d.]+", path.read_text(encoding="utf-8"))
                if not result:
                    raise RuntimeError(f"Trial did not complete the exhaustion run. See {path}")
                print(f"{label}: {result[0]}", flush=True)
            finally:
                for process in processes:
                    if process.poll() is None:
                        process.wait(timeout=timeout + 20)


def network_trial(output, args):
    prefix, chunk = TIMED_CASES.get(args.case, (args.case, BASE_CHUNK))
    suffix = f"-r{args.trial}" if args.case in TIMED_CASES or args.trial > 1 else ""
    if args.mode == "worker":
        label = f"{prefix}{suffix}-{args.device}"
        command = ["WorkerMain", args.coordinator, str(args.port)]
        if args.case == "abort" and args.device == "W1":
            command.append("1")
    else:
        label = f"{prefix}{suffix}-C"
        if args.case == "smoke":
            command = ["CoordinatorMain", str(args.port), "1"]
        elif args.case == "fault":
            command = configured(args.port, alphabet=ALPHABET[:24], length=6, dashboard=True)
        elif args.case == "abort":
            command = configured(args.port, 20_000_000, ABORT_FIXTURE, dashboard=True)
        else:
            command = configured(args.port, chunk)
    return subprocess.call(log_command(output, label, *command))


def assemble(output, args):
    sys.dont_write_bytecode = True
    sys.path.insert(0, str(ROOT / "docs"))
    from demo_report import log_entries, render, trials

    notes = json.loads(args.notes.read_text(encoding="utf-8")) if args.notes else {}
    config = json.loads((ROOT / "docs/demo_results.example.json").read_text(encoding="utf-8"))
    config.update(team=notes.get("team", "Distributed Systems team"),
                  environment=notes.get("environment", "Recorded local and physical LAN measurements"))

    def recorded_host(log):
        for _, line in log_entries(output, log):
            if line.startswith("HARDWARE "):
                return json.loads(line[9:]).get("hostname", "").strip().casefold()
        return ""

    def measured(prefix, chunk, workers, *, lan=False):
        accepted = []
        for path in sorted(output.glob(f"{prefix}-r*-C.log")):
            try:
                trials(output, [path.name], config["candidates"], chunk, workers)
                if lan:
                    label = path.name.removesuffix("-C.log")
                    peers = [f"{label}-W{device}.log" for device in range(1, workers + 1)]
                    if not all(any(line == "PROCESS_EXIT=0" for _, line in log_entries(output, peer))
                               for peer in peers):
                        raise ValueError("expected a successful Worker log from each assigned device")
                    hosts = [recorded_host(log) for log in [path.name, *peers]]
                    if not all(hosts) or len(set(hosts)) != len(hosts):
                        print(f"Check {path.name}: hostnames did not identify each physical device separately",
                              file=sys.stderr)
            except (OSError, ValueError) as error:
                print(f"Skipped {path.name}: {error}", file=sys.stderr)
            else:
                accepted.append(path.name)
        return accepted

    baseline = measured("scale-1-devices", BASE_CHUNK, 1)
    local_worker = output / baseline[0].replace("-C.log", "-W-local.log") if baseline else None
    cores = (re.search(r"Worker threads: (\d+) \(available physical cores\)", local_worker.read_text(encoding="utf-8"))
             if local_worker and local_worker.is_file() else None)
    config["local"].update(one_thread_logs=measured("local-1-thread", BASE_CHUNK, 1),
                           all_core_logs=baseline, all_threads=int(cores[1]) if cores else None)
    for group in config["scaling"]:
        count = len(group["devices"])
        group["logs"] = baseline if count == 1 else measured(f"scale-{count}-devices", BASE_CHUNK, count - 1, lan=True)
    for row in config["chunks"]:
        size = row["size"]
        row["logs"] = (config["scaling"][-1]["logs"] if size == BASE_CHUNK
                       else measured(f"chunk-{size}", size, 3, lan=True))
        row["tail_ms"] = notes.get("tails_ms", {}).get(str(size))
    for item in config["hardware"]:
        device = item["id"]
        if device == "C":
            item["log"] = baseline[0] if baseline else None
        else:
            item["log"] = next((path.name for path in sorted(output.glob(f"*-{device}.log"))
                                if any(line.startswith("HARDWARE ") for _, line in log_entries(output, path.name))), None)
        item["link"] = notes.get("links", {}).get(device, "")
    config["chunk_observation"] = notes.get("chunk_observation", "")
    fault_log = notes.get("fault", {}).get("log") or "fault-C.log"
    if (output / fault_log).is_file():
        config["fault"] = {**notes.get("fault", {}), "log": fault_log}
    abort_log = notes.get("cancellation", {}).get("coordinator_log") or "abort-C.log"
    if (output / abort_log).is_file():
        prefix = abort_log.removesuffix("-C.log")
        config["cancellation"] = {"worker_logs": [log.name for log in sorted(output.glob(f"{prefix}-W*.log"))],
                                  **notes.get("cancellation", {}), "coordinator_log": abort_log}

    filename = Path(args.filename)
    if filename.name != args.filename or filename.suffix.lower() != ".pdf":
        raise ValueError("use a PDF filename inside the output directory")
    report, manifest = output / filename, (output / filename).with_suffix(".json")
    if report.exists() or manifest.exists():
        raise ValueError("choose a fresh report filename")
    pdf = render(config, output)
    output.mkdir(parents=True, exist_ok=True)
    with report.open("xb") as stream:
        stream.write(pdf)
    with manifest.open("x", encoding="utf-8") as stream:
        json.dump(config, stream, indent=2)
        stream.write("\n")
    for group in config["scaling"]:
        print(f"{len(group['devices'])} device(s): {len(group['logs'])} timed trials")
    print(f"Created {report}")


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("--output", type=Path, default=ROOT / "bin/demo-logs/team")
    modes = parser.add_subparsers(dest="mode", required=True)
    modes.add_parser("build")
    local = modes.add_parser("local")
    local.add_argument("--trials", type=int, default=3)
    local.add_argument("--timeout", type=int, default=180)
    for mode in ("coord", "worker"):
        command = modes.add_parser(mode)
        command.add_argument("case", choices=CASES)
        if mode == "worker":
            command.add_argument("device", choices=("W1", "W2", "W3"))
            command.add_argument("coordinator")
        command.add_argument("--trial", type=int, default=1)
        command.add_argument("--port", type=int, default=5000)
    report = modes.add_parser("report")
    report.add_argument("--filename", default="team-report.pdf")
    report.add_argument("--notes", type=Path)
    args = parser.parse_args()
    output = args.output.resolve()
    try:
        if args.mode == "build":
            build(output)
        elif args.mode == "local":
            if args.trials < 1 or args.timeout < 1:
                parser.error("trials and timeout must be positive")
            local_trials(output, args.trials, args.timeout)
        elif args.mode == "report":
            assemble(output, args)
        else:
            if args.trial < 1 or not 1 <= args.port <= 65535:
                parser.error("trial must be positive and port must be between 1 and 65535")
            return network_trial(output, args)
    except (OSError, ValueError, RuntimeError, subprocess.SubprocessError) as error:
        parser.error(str(error))
    except ModuleNotFoundError as error:
        parser.error(str(error) + ". Report mode requires ReportLab.")
    return 0


if __name__ == "__main__":
    raise SystemExit(main())
