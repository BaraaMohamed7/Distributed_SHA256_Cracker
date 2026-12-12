package coordinator;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.concurrent.Executors;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.TimeUnit;

public final class Dashboard implements AutoCloseable {
    private final CoordinatorListener coordinator;
    private final ScheduledExecutorService refresh = Executors.newSingleThreadScheduledExecutor();
    private final Map<Long, Long> previousHashes = new HashMap<>();
    private final boolean terminal;
    private long previousTime = System.nanoTime();
    private boolean closed;
    private volatile Reading latest;

    record Snapshot(long time, long searched, long keyspace, String status, List<WorkerStatus> workers) {}

    record WorkerStatus(long id, String ip, String deviceType, int activeCores, int configuredThreads,
                        String state, long heartbeatAge, long hashes) {}

    record WorkerReading(WorkerStatus worker, double hashesPerSecond) {}

    record Reading(Snapshot snapshot, double hashesPerSecond, List<WorkerReading> workers) {}

    public Dashboard(CoordinatorListener coordinator) {
        this(coordinator, true);
    }

    Dashboard(CoordinatorListener coordinator, boolean terminal) {
        this.coordinator = coordinator;
        this.terminal = terminal;
        tick();
        refresh.scheduleAtFixedRate(this::tick, 1, 1, TimeUnit.SECONDS);
    }

    private synchronized void tick() {
        if (!closed) {
            update();
            if (terminal) {
                render("Live");
            }
        }
    }

    Reading reading() {
        return latest;
    }

    @Override
    public synchronized void close() {
        if (closed) {
            return;
        }
        closed = true;
        refresh.shutdownNow();
        update();
        if (terminal) {
            render("Final");
        }
    }

    private void update() {
        Snapshot snapshot = coordinator.dashboardSnapshot();
        double seconds = Math.max(1, snapshot.time() - previousTime) / 1_000_000_000.0;
        Map<Long, Long> currentHashes = new HashMap<>();
        List<WorkerReading> readings = new ArrayList<>();
        double totalRate = 0;
        for (WorkerStatus worker : snapshot.workers()) {
            long previous = previousHashes.getOrDefault(worker.id(), 0L);
            double rate = Math.max(0, worker.hashes() - previous) / seconds;
            totalRate += rate;
            currentHashes.put(worker.id(), worker.hashes());
            readings.add(new WorkerReading(worker, rate));
        }
        previousHashes.clear();
        previousHashes.putAll(currentHashes);
        previousTime = snapshot.time();
        latest = new Reading(snapshot, totalRate, List.copyOf(readings));
    }

    private void render(String title) {
        Reading reading = latest;
        Snapshot snapshot = reading.snapshot();
        double fraction = (double) snapshot.searched() / snapshot.keyspace();
        int filled = (int) (24 * fraction);
        StringBuilder rows = new StringBuilder();
        for (WorkerReading entry : reading.workers()) {
            WorkerStatus worker = entry.worker();
            double age = worker.heartbeatAge() / 1_000_000_000.0;
            rows.append(String.format(Locale.US,
                    "  %-4d %-15s %-24s %-9s %-10s %-20s %,13.0f%n",
                    worker.id(), worker.ip(), worker.deviceType().replaceAll("\\p{C}", "?"),
                    worker.activeCores() + "/" + worker.configuredThreads(), worker.state(),
                    String.format(Locale.US, "%s (%.1fs)", age >= 2 ? "delayed" : "healthy", age),
                    entry.hashesPerSecond()));
        }
        System.out.printf(Locale.US,
                "%n%s cluster dashboard%n[%s%s] %6.2f%%   %,d / %,d candidates   %,.0f hashes/s%n%s%s",
                title, "#".repeat(filled), "-".repeat(24 - filled), 100 * fraction, snapshot.searched(),
                snapshot.keyspace(), reading.hashesPerSecond(), rows.isEmpty() ? "  No connected workers." + System.lineSeparator()
                        : "  ID   IP              Hostname / Device        Cores     State      Heartbeat                 Hashes/s"
                        + System.lineSeparator(), rows);
    }
}
