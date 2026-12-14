# Physical team demo

## Record Worker logs with Java

Use the [standard Java build](../README.md#build-and-run). On a Worker device, replace `COORDINATOR_IP` with the address printed or supplied by your Coordinator. Use the same port as the Coordinator's TCP listener.

```sh
java -cp out ReportWorker W1 COORDINATOR_IP 5000 bin/demo-logs/team/scale-2-devices-r1-W1.log
```

`ReportWorker` launches the normal Worker in a separate JVM and writes host hardware, Worker output, and the process exit code to the requested log. It prints the Worker PID so you can identify the process during a fault test. Use a new filename for each run. Append `1` to limit the Worker to one search thread. Copy the saved logs to the Coordinator for report generation.

For an assisted session, the Coordinator operator can package the compiled classes with a local `report-session.properties` resource at the JAR root. It contains `host`, `port` (the session control port), `worker_port` (the Coordinator TCP port), and the session `token`. Use `ReportWorker` as the JAR's main class. Keep session settings in the local build output.

```sh
jar --create --file bin/report-worker.jar --main-class ReportWorker -C out . -C bin/session-config report-session.properties
java -jar bin/report-worker.jar W1
```

In assisted mode, the launcher reads the Coordinator's session instructions and uploads each completed log. Worker devices need only Java 17+. The Coordinator can use the PDF generator in Section 7 to render the report.

## Run directly from the repository

Use the same checkout on each device. The launcher uses Python 3.9+ and JDK 17+. On Windows substitute `py -3` for `python3`. No shared JAR is needed. Each device builds its own copy into `bin/demo-logs/team/`.

**Functional tests on one laptop**

```sh
python3 tests/team_demo.py build
java -cp bin/demo-logs/team/team.jar common.MessageCodecTest
java -cp bin/demo-logs/team/team.jar ConfiguredSearchTest
java -cp bin/demo-logs/team/team.jar WorkerRecoveryTest
java -cp bin/demo-logs/team/team.jar AbortWorkersTest
```

These checks exercise the protocol, configured search, worker recovery, and cancellation over loopback. For the full report's matched one-device baseline, run the following on the Coordinator. It builds locally, then alternates one thread and default cores for three trials each.

```sh
python3 tests/team_demo.py local
```

**LAN trials from the same checkout**

Run `python3 tests/team_demo.py build` on every Worker. Run it on C as well if you skipped the local baseline. To verify the network, run `python3 tests/team_demo.py coord smoke` on C and `python3 tests/team_demo.py worker smoke W1 COORDINATOR_IP` on W1. Expect `match=bb index=3`.

For timed runs, start the Coordinator and then the listed Workers. Replace `COORDINATOR_IP` with C's LAN IP. Repeat with `--trial 2` and `--trial 3` on all participating devices after trial 1 finishes.

```sh
# On C
python3 tests/team_demo.py coord scale-3 --trial 1

# On W1
python3 tests/team_demo.py worker scale-3 W1 COORDINATOR_IP --trial 1

# On W2
python3 tests/team_demo.py worker scale-3 W2 COORDINATOR_IP --trial 1
```

| Case | Worker devices | Chunk size |
| --- | --- | ---: |
| `scale-2` | W1 | 1,000,000 |
| `scale-3` | W1 and W2 | 1,000,000 |
| `scale-4` | W1, W2 and W3 | 1,000,000 |
| `small` | W1, W2 and W3 | 100,000 |
| `large` | W1, W2 and W3 | 4,000,000 |

Use `fault` or `abort` as the case on C and the participating Workers to run the dashboard rehearsals described below. For `abort`, start W1 first and W2 after the first assignment. The launcher selects one thread on W1. The web results stay open on C until `Ctrl+C`.

**Generate the report on C**

Copy the three Workers' `bin/demo-logs/team/*.log` files into C's `bin/demo-logs/team/`, keeping their names. Then run the following from the repository root.

```sh
uv run --with reportlab python tests/team_demo.py report
```

The PDF and its input manifest appear as `bin/demo-logs/team/team-report.pdf` and `team-report.json`. Use `report --filename team-report-v2.pdf` for another export. The optional `report --notes FILE.json` accepts team name (`team`), per-device `links`, `tails_ms` keyed by chunk size, `chunk_observation`, `fault.fault_to_requeue_ms`, and `cancellation` timing fields from [Section 7](#7-generate-the-pdf-report). For a repeated fault or cancellation rehearsal, set `fault.log` or `cancellation.coordinator_log` to the chosen log filename.

For a LAN timing trial, the generator checks the Coordinator's full exhaustion log and the successful Worker logs for that trial. It flags missing or repeated hostnames for you to confirm the device identities. Missing device or timing evidence appears as pending in the PDF. Pass `--output DIR` before the subcommand to keep a separate set of runs.

## Manual procedure

Run this from the repository root. C is the Coordinator device. W1, W2, and any additional Workers are separate physical devices on the same LAN or Wi-Fi. Use `192.168.1.20` as an example only and replace it with C's actual address. The benchmark has one intentional exception. In the one-device baseline, both processes run on C.

## 1. Prepare the devices

1. Build the JAR once from the agreed revision. Copy `sha256-cluster.jar` and `docs/demo_timer.py` to each device, keeping the same relative layout. Record the revision with `git rev-parse --short HEAD`. Each device needs Java 17 or newer. The log recorder uses Python 3. On Windows, use `py -3` in place of `python3` if needed.
2. Connect the devices to the same network. Find C's LAN IP with `ip -br -4 address` on Linux, `ipconfig` on Windows, or Network settings on macOS. Allow inbound TCP port `5000` on C.
3. Open one terminal on each machine. Keep the Coordinator terminal and browser visible on C. Keep every Worker terminal visible for the cancellation test.

Build on Linux or macOS.

```sh
mkdir -p out
find src -name '*.java' -print0 | xargs -0 javac --release 17 -d out
jar --create --file sha256-cluster.jar -C out .
```

Build on Windows PowerShell.

```powershell
New-Item -ItemType Directory -Force -Path out | Out-Null
$sources = Get-ChildItem -Path src -Recurse -File -Filter '*.java' | ForEach-Object { $_.FullName }
javac --release 17 -d out $sources
jar --create --file sha256-cluster.jar -C out .
```

The recorder writes a `HARDWARE` record at startup with the host's CPU model, physical core count, RAM, OS, and Java version when available. It prints the child Java PID, timestamps each line, and logs the process exit. It uses a local monotonic clock for elapsed time. Use unique log names for every case, device, and trial. The examples use the ignored `bin/demo-logs/` directory.

## 2. Smoke test the LAN

On C, start the Coordinator and wait for `Coordinator listening on TCP port 5000`.

```sh
python3 docs/demo_timer.py bin/demo-logs/smoke-C.log java -cp sha256-cluster.jar CoordinatorMain 5000 1
```

On W1, run the Worker. Replace the IP address as needed.

```sh
python3 docs/demo_timer.py bin/demo-logs/smoke-W1.log java -cp sha256-cluster.jar WorkerMain 192.168.1.20 5000
```

Expect `Worker threads: ...` on W1 and `match=bb index=3` on C. If the Worker cannot connect, confirm the IP, network, firewall, and Coordinator port before continuing.

## 3. Show the dashboard and run the course vectors

For the first dashboard run, use the published exhaustion case to give the team time to connect.

```sh
python3 docs/demo_timer.py bin/demo-logs/dashboard-C.log java -cp sha256-cluster.jar CoordinatorMain 5000 0000000000000000000000000000000000000000000000000000000000000000 abcdefghijklmnopqrstuvwxyz0123456789 5 1000000 --web-dashboard
```

1. Open the exact `Web dashboard: http://127.0.0.1:…/` URL printed on C. The web page is local to C and uses a separate port from the Workers' TCP port.
2. Start W1 using the command below. Wait for its first `assigned` line, then have W2 run the same command with its own log name. Start the remaining Workers promptly. For a late-join rehearsal with more time, use the longer workload in Section 4.
3. Show the new row appearing and the allocated ranges in the Coordinator log. Then show IP, hostname or device type, active and configured cores, heartbeat health, individual hashes/s, total hashes/s, and searched percentage on the dashboard. Capture a screenshot with at least two active devices.
4. For exhaustion, expect `status=NOT_FOUND`, Workers exiting successfully, and `100.00%` in the dashboard. Save the final view. Press `Ctrl+C` in C's terminal to close the dashboard before starting the next job. The Coordinator wrapper logs `PROCESS_EXIT=130` if you interrupt a completed web session this way.

```sh
python3 docs/demo_timer.py bin/demo-logs/dashboard-W1.log java -cp sha256-cluster.jar WorkerMain 192.168.1.20 5000
```

Run the other three vectors in fresh jobs. Reuse the command shape in Section 3, with the digest below and a fresh log name. The lower-bound case can finish on W1 before the other devices join. It verifies index zero.

| Case | SHA-256 digest | Expected Coordinator output |
| --- | --- | --- |
| Lower boundary | `ed968e840d10d2d313a870bc131a4e2c311d7ad09bdf32b3418147221f51a6e2` | `match=aaaaa index=0` |
| Medium | `4bb69746315810346f5e4262a0c4e3bc5ee6e609625c9afee2b32b9e06fbd75f` | `match=z9x2a index=43654176` |
| Upper boundary | `fd5f56b40a79a385708428e7b32ab996a681080a166a2206e750eb4819186145` | `match=99999 index=60466175` |

For the instructor's stress case, use the given digest, the course alphabet, length `6`, and the tested chunk size. [Course vectors and requirements](SUBMISSION.md#course-test-vectors)

## 4. Disconnect a Worker during an assignment

Rehearse with the course exhaustion case. If it ends too quickly, use the following longer rehearsal input. It has a fixed 24-symbol alphabet at length 6 and a space of `191,102,976` candidates. Keep a chunk size that the slowest Worker finishes comfortably within the 30-second lease. The official stress case uses the instructor's digest.

```sh
python3 docs/demo_timer.py bin/demo-logs/fault-C.log java -cp sha256-cluster.jar CoordinatorMain 5000 0000000000000000000000000000000000000000000000000000000000000000 abcdefghijklmnopqrstuvwx 6 1000000 --web-dashboard
```

1. Open the dashboard. Start W1 and W2 with fresh log names. Keep W2 connected throughout the fault. Confirm W1 is `Searching`, note its Java PID from its local wrapper, and find its latest `assigned` line on C.
2. On the **W1 device**, force-stop only its Java process from a second terminal. Replace `12345` with the PID printed by W1's current wrapper. For a separate network-loss trial, turn off Wi-Fi or unplug Ethernet on W1 only and record the time the action was visible.

   Linux or macOS

   ```sh
   kill -KILL 12345
   ```

   Windows PowerShell

   ```powershell
   Stop-Process -Id 12345 -Force
   ```

3. Keep C and W2 running. Find `lost (...)` and `Requeued [start,end), attempt=NEW` on C, then find that same interval assigned to a surviving Worker. The old and new attempt IDs should differ. W1's row should disappear and its sampled unfinished work can drop from the progress bar. The survivor should continue and the exhaustion run should finish correctly.
4. Save the original assignment, the requeue, the new assignment, and final result. The latest assignment before the fault may have just completed. Use the actual requeued interval to identify the matching original log line. On C, subtract the requeue timestamp from the retry assignment timestamp to get the time spent waiting for a new assignee. Separately record fault-to-requeue from a common camera timeline or synchronized capture. A TCP close can trigger recovery quickly. A silent link can be detected by heartbeat timeout, around four seconds after the last received heartbeat.

## 5. Show global cancellation

Start a fresh job using the published medium vector and get at least two Workers actively searching. Open the web dashboard before launching them. A successful overlap run shows `ABORT sent to … worker(s)` on C, `stopped after ABORT` followed by `PROCESS_EXIT=0` on affected Workers, and a final match on C. If everyone else already finished their ranges, repeat with the instructor stress case or the controlled rehearsal below.

For a predictable rehearsal with C, W1, and W2, this published JAR accepts a synthetic target at the **first candidate of the second chunk**. The target is `l6ydu` at index `20000000`.

On C

```sh
python3 docs/demo_timer.py bin/demo-logs/abort-C.log java -cp sha256-cluster.jar CoordinatorMain 5000 792e243d1daac1259afc4f61f619d520f37e220c3c0883d65c1559bce7fc832b abcdefghijklmnopqrstuvwxyz0123456789 5 20000000 --web-dashboard
```

On W1, the busy Worker. Start this first with one search thread so the first range stays in progress.

```sh
python3 docs/demo_timer.py bin/demo-logs/abort-W1.log java -cp sha256-cluster.jar WorkerMain 192.168.1.20 5000 1
```

After C prints W1's `[0, 20000000)` assignment, immediately start W2, the finder. Confirm W2 gets `[20000000, 40000000)`. If W1 already took the second chunk, restart the rehearsal and launch W2 sooner.

```sh
python3 docs/demo_timer.py bin/demo-logs/abort-W2.log java -cp sha256-cluster.jar WorkerMain 192.168.1.20 5000
```

**Record two timing measures.** Save C's `Workers disconnected … ms after ABORT` as the dispatch-to-TCP-close measurement. For process exit, use one video showing the relevant screens and count frames to each affected Worker's `PROCESS_EXIT=0` marker. In the controlled rehearsal, starting at the frame before W2 launches gives a conservative upper bound because that happens before it can find the target. If that bound is under one second, the actual match-to-exit interval was also under one second. If it exceeds a second, the bound alone is inconclusive. For the official medium or stress run, use the video's first visible Coordinator match or ABORT event as an explicitly labelled proxy unless you have a synchronized capture of the finder reporting its match. Keep the reported TCP time separate from process timing.

## 6. Measure performance for the two-page report

Collect the timing runs without the dashboard and without injecting faults. For each configuration, collect at least three successful trials, use the median, and keep the raw logs. The Coordinator recorder prints `EXHAUSTION_MS` from the first assignment until `status=NOT_FOUND` on its own clock.

**Fixed-work command on C.** Reuse the exact digest, alphabet, candidate length, and chunk size in the speedup trials. Change the log name for each run.

```sh
python3 docs/demo_timer.py bin/demo-logs/scale-3-devices-r1-C.log java -cp sha256-cluster.jar CoordinatorMain 5000 0000000000000000000000000000000000000000000000000000000000000000 abcdefghijklmnopqrstuvwxyz0123456789 5 1000000
```

**Workers.** Start the chosen Workers as soon as C prints the listening line. Keep the start sequence comparable in each run. Use the normal Worker command and distinct log names, with these changes.

| Experiment | Commands and controls |
| --- | --- |
| One thread vs all physical cores | On the same machine, use one Worker only. Run once with `WorkerMain 127.0.0.1 5000 1` and on the comparison runs omit `1`. Repeat each configuration. Record the exact detected thread count. The standalone `java -cp sha256-cluster.jar engine.BenchMark.EngineBenchmark bin/demo-logs/engine.csv` also measures local thread scaling. |
| 1, 2, 3, and N physical devices | For 1 device, run C and one Worker on C using `127.0.0.1` with default threads. For 2, run C and one remote Worker. For 3, use C and two remote Workers. For N, use C and all remaining devices. Record the device IDs and how many Workers actually received assignments. |
| Chunk-size tradeoff | Hold the physical device set and thread counts fixed. Try `100000`, `1000000`, and a larger chunk such as `4000000` if the slowest device can finish it inside the lease. Record median time, assignment count, lease expiries, and the tail delay after the first Worker becomes idle while a peer is still working. The end of a Worker's final assigned range is approximate unless you capture its result time. Use dashboard or logs from a separate observation run for tail evidence. |

Record hardware and timings with these columns.

| Evidence | Columns to capture |
| --- | --- |
| Hardware | Device ID, role, CPU model, physical cores, Worker thread count, RAM, OS, Java version, and LAN or Wi-Fi |
| Scaling | Physical devices and Workers, chunk size, trial 1–3 timings, median seconds, speedup, evidence log paths |
| Fault | Device and fault, original bounds and attempt, new Worker and attempt, fault-to-requeue and requeue-to-retry milliseconds, final result |
| Cancellation | Finder, number of affected Workers, timing origin and method, latest successful Worker process exit, separate Coordinator TCP timing, log or video path |

Calculate `speedup = median one-device time / median N-device time`. Use `median one-thread time / median all-cores time` for the local comparison. Plot device count against speedup. For fixed-work throughput, divide `60,466,176` by mean or median seconds, and label the statistic you used. In the report, explain that small chunks have more dispatches and large ones can leave a slow device holding the final range. Use actual numbers from the logged runs. Put hardware and the speedup chart on page 1 and chunk size, recovery, and cancellation evidence on page 2.

## 7. Generate the PDF report

1. Copy `docs/demo_results.example.json` to `bin/demo-logs/demo-results.json`. Set each `hardware` entry's `log` to a Worker or Coordinator log recorded on that device. The generator reads its `HARDWARE` entry. Fill `link` with the connection actually used in the demo. For older logs or a missing field, enter `cpu`, `cores`, `ram`, `os`, or `java` in the entry. Nonempty manual values take precedence. Log paths are relative to the copied JSON file. For example, when the files are in `bin/demo-logs/`, use `"logs": ["scale-3-devices-r1-C.log", "scale-3-devices-r2-C.log", "scale-3-devices-r3-C.log"]`.
2. Use Coordinator logs for the local, scaling, and chunk trials. Fill in the number of Workers for the chunk-size comparison, and use clean exhaustion runs with the declared keyspace and chunk size. An empty list produces a pending result. For the fault trial, add the Coordinator log and the observed fault-to-requeue time if measured. For cancellation, add the Coordinator log, logs from the affected Workers, and the latest exit latency measured on the common timeline. Set `timing_origin` to `match` for a measured match-to-exit interval, `upper_bound` for the controlled rehearsal, or `proxy` for a visible Coordinator event. Leave both timing fields `null` if pending.
3. Install ReportLab in your Python environment once, then generate the report.

   ```sh
   python3 -m pip install reportlab
   python3 docs/demo_report.py bin/demo-logs/demo-results.json bin/demo-logs/team-report.pdf
   ```

   With `uv`, use `uv run --with reportlab python docs/demo_report.py bin/demo-logs/demo-results.json bin/demo-logs/team-report.pdf`. Choose a new output filename when regenerating a report.

The generator checks full-range exhaustion, chunk size, and participating Worker counts before comparing performance logs. It calculates medians and speedup, extracts requeue and TCP timings, and keeps manually observed process-exit timing separate. Review the PDF and fill any pending physical measurements before submitting.

For a loopback preview, `local.blackbox_results` can point to a passing saved black-box results JSON. Leave the local trial log lists empty when using it. The report labels its workload and timing window separately from the physical scaling trials.
