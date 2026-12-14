"""Run a demo process and mirror its timestamped output to a fresh log."""

import argparse
from datetime import datetime, timezone
import json
from pathlib import Path
import platform
import re
import subprocess
from threading import Event, Timer
import time


def probe(*command):
    try:
        return subprocess.check_output(command, stderr=subprocess.STDOUT, text=True, errors="replace",
                                       timeout=5).strip()
    except (OSError, subprocess.SubprocessError):
        return ""


def read_system_file(path):
    try:
        return Path(path).read_text(encoding="utf-8", errors="replace")
    except OSError:
        return ""


def hardware(java):
    system = platform.system()
    cpu, cores, memory = "", None, None
    if system == "Linux":
        cpuinfo = read_system_file("/proc/cpuinfo")
        model = re.search(r"^model name\s*:\s*(.+)$", cpuinfo, re.MULTILINE)
        cpu = model[1] if model else ""
        topology = Path("/sys/devices/system/cpu")
        siblings = {read_system_file(path).strip() for path in topology.glob("cpu[0-9]*/topology/core_cpus_list")}
        if not siblings - {""}:
            siblings = {read_system_file(path).strip()
                        for path in topology.glob("cpu[0-9]*/topology/thread_siblings_list")}
        cores = len(siblings - {""}) or None
        ram = re.search(r"^MemTotal:\s+(\d+) kB", read_system_file("/proc/meminfo"), re.MULTILINE)
        memory = int(ram[1]) * 1024 if ram else None
    elif system == "Darwin":
        cpu = probe("sysctl", "-n", "machdep.cpu.brand_string")
        core_value = probe("sysctl", "-n", "hw.physicalcpu")
        memory_value = probe("sysctl", "-n", "hw.memsize")
        cores = int(core_value) if core_value.isdecimal() else None
        memory = int(memory_value) if memory_value.isdecimal() else None
    elif system == "Windows":
        output = probe("powershell.exe", "-NoProfile", "-NonInteractive", "-Command",
                       "$p=Get-CimInstance Win32_Processor; "
                       "@{ cpu=($p.Name | Select-Object -First 1); "
                       "cores=($p | Measure-Object NumberOfCores -Sum).Sum; "
                       "memory=(Get-CimInstance Win32_ComputerSystem).TotalPhysicalMemory } | ConvertTo-Json -Compress")
        if output:
            try:
                specs = json.loads(output)
                cpu = specs["cpu"] or ""
                cores = int(specs["cores"]) if specs["cores"] else None
                memory = int(specs["memory"]) if specs["memory"] else None
            except (TypeError, ValueError, KeyError):
                pass

    version = re.search(r'version "([^"]+)"', probe(java, "-version")) if java else None
    os_name = platform.mac_ver()[0] if system == "Darwin" else platform.release()
    return {"hostname": platform.node(), "cpu": (cpu or platform.processor() or platform.machine()).strip(), "cores": cores,
            "ram": f"{memory / 1024**3:.1f} GiB" if memory else "",
            "os": f"{system} {os_name}".strip(), "java": version[1] if version else ""}


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("--timeout", type=int, help="Maximum seconds to run the child process")
    parser.add_argument("log", type=Path)
    parser.add_argument("command", nargs=argparse.REMAINDER)
    args = parser.parse_args()
    if not args.command:
        parser.error("provide the command to run after the log path")
    if args.timeout is not None and args.timeout < 1:
        parser.error("timeout must be positive")

    args.log.parent.mkdir(parents=True, exist_ok=True)
    try:
        log = args.log.open("x", encoding="utf-8")
    except FileExistsError:
        parser.error(f"{args.log} already exists. Use a new trial name.")

    with log:
        executable = args.command[0]
        java = executable if Path(executable).name.lower() in ("java", "java.exe") else None
        specs = hardware(java)
        launched = time.monotonic()

        def record(line, now):
            utc = datetime.now(timezone.utc).isoformat(timespec="milliseconds")
            entry = f"{utc}  +{now - launched:.3f}s  {line}"
            print(entry, flush=True)
            print(entry, file=log, flush=True)

        record("HARDWARE " + json.dumps(specs, ensure_ascii=True), launched)
        try:
            child = subprocess.Popen(args.command, stdout=subprocess.PIPE, stderr=subprocess.STDOUT,
                                     text=True, encoding="utf-8", errors="replace")
        except OSError as error:
            record(str(error), time.monotonic())
            return 1

        record(f"PID {child.pid}", time.monotonic())
        timed_out = Event()

        def stop_at_deadline():
            if child.poll() is None:
                timed_out.set()
                child.kill()

        deadline = Timer(args.timeout, stop_at_deadline) if args.timeout is not None else None
        if deadline:
            deadline.start()
        first_assignment = None
        try:
            for output in child.stdout:
                now = time.monotonic()
                line = output.rstrip("\r\n")
                record(line, now)
                if first_assignment is None and re.match(r"^Worker \d+ assigned \[", line):
                    first_assignment = now
                if line == "status=NOT_FOUND" and first_assignment is not None:
                    record(f"EXHAUSTION_MS={(now - first_assignment) * 1000:.1f}", now)
            code = child.wait()
        except KeyboardInterrupt:
            if child.poll() is None:
                child.terminate()
                try:
                    child.wait(timeout=3)
                except subprocess.TimeoutExpired:
                    child.kill()
                    child.wait()
            code = 130
        finally:
            if deadline:
                deadline.cancel()
            child.stdout.close()
        if timed_out.is_set():
            record("PROCESS_TIMED_OUT", time.monotonic())
            code = 124
        record(f"PROCESS_EXIT={code}", time.monotonic())
        return code


if __name__ == "__main__":
    raise SystemExit(main())
