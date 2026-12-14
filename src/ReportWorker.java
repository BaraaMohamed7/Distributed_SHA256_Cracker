import com.sun.management.OperatingSystemMXBean;
import common.ProcessorCount;

import java.io.IOException;
import java.lang.management.ManagementFactory;
import java.net.HttpURLConnection;
import java.net.InetAddress;
import java.net.Proxy;
import java.net.URI;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardOpenOption;
import java.time.Instant;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Properties;
import java.util.Set;
import java.util.concurrent.TimeUnit;
import java.util.regex.Pattern;

/** The team's report worker launcher. Requires a Java 17+ runtime. */
public final class ReportWorker {
    private record Trial(String label, Process process, Path raw, long start) {}
    private static final long SECOND = TimeUnit.SECONDS.toNanos(1);

    public static void main(String[] args) throws Exception {
        if ((args.length != 1 && args.length != 4 && args.length != 5) || !args[0].matches("W[123]")) {
            System.err.println("Usage: java -cp out ReportWorker W1|W2|W3 HOST PORT LOG [THREADS]");
            System.err.println("Or, for a packaged report session: java -jar report-worker.jar W1|W2|W3");
            System.exit(2);
            return;
        }
        try {
            if (args.length > 1) {
                System.exit(recordDirect(args));
                return;
            }
            Properties session = new Properties();
            try (var resource = ReportWorker.class.getResourceAsStream("/report-session.properties")) {
                if (resource == null) {
                    throw new IOException("Missing report-session.properties. Use the HOST PORT LOG arguments for a direct run.");
                }
                session.load(resource);
            }
            run(args[0], session);
        } catch (IOException | IllegalArgumentException failure) {
            System.err.println("Report Worker: " + failure.getMessage());
            System.exit(1);
        }
    }

    private static int recordDirect(String[] args) throws IOException, InterruptedException {
        Path log = Path.of(args[3]).toAbsolutePath();
        if (Files.exists(log)) {
            throw new IOException("Log already exists: " + log);
        }
        Files.createDirectories(log.getParent());
        String specs = hardware();
        String threads = args.length == 5 ? args[4] : null;
        Trial trial = start(args[0], args[1], args[2], threads, log.getParent());
        System.out.println("Recording Worker PID " + trial.process().pid() + " in " + log);
        try {
            int exit = trial.process().waitFor();
            saveLog(log, trial, specs);
            System.out.println("Saved " + log);
            return exit;
        } finally {
            if (trial.process().isAlive()) {
                trial.process().destroyForcibly();
            }
        }
    }

    private static void run(String device, Properties session) throws Exception {
        String host = session.getProperty("host");
        String token = session.getProperty("token");
        String workerPort = session.getProperty("worker_port", "5000");
        if (host == null || host.isBlank() || token == null || token.isBlank()) {
            throw new IOException("The report session needs a host and token");
        }
        URI service = URI.create("http://" + host + ":" + session.getProperty("port"));
        if (service.getPort() < 1 || service.getPort() > 65535) {
            throw new IOException("The report session needs a valid control port");
        }
        Path logDir = Files.createDirectories(Path.of("report-logs-" + Integer.toHexString(token.hashCode()), device));
        String hardware = hardware();
        Set<String> completed = new HashSet<>();
        Set<String> dropped = new HashSet<>();
        Trial active = null;
        long nextNotice = System.nanoTime() + 10 * SECOND;
        long timeout = System.nanoTime() + 300 * SECOND;
        System.out.println(device + " waiting for " + service);
        try {
            while (System.nanoTime() < timeout) {
                String state;
                try {
                    state = request(service, token, "/poll/" + device, null);
                } catch (IOException failure) {
                    if (System.nanoTime() >= nextNotice) {
                        System.out.println("Still waiting: " + failure.getMessage());
                        nextNotice = System.nanoTime() + 10 * SECOND;
                    }
                    Thread.sleep(300);
                    continue;
                }
                timeout = System.nanoTime() + 60 * SECOND;
                if (active != null) {
                    if (active.process().isAlive() && (System.nanoTime() - active.start() >= 100 * SECOND
                            || (active.label().equals(stringField(state, "drop")) && dropped.add(active.label())))) {
                        active.process().destroyForcibly();
                    }
                    if (!active.process().isAlive()) {
                        Path log = logDir.resolve(active.label() + "-" + device + ".log");
                        if (!Files.exists(log)) {
                            saveLog(log, active, hardware);
                        }
                        try {
                            request(service, token, "/log/" + device + "/" + active.label(), Files.readAllBytes(log));
                        } catch (IOException failure) {
                            System.out.println("Could not send " + log + ": " + failure.getMessage());
                            Thread.sleep(300);
                            continue;
                        }
                        completed.add(active.label());
                        System.out.println("Sent " + log);
                        active = null;
                    }
                }
                if (active == null && flag(state, "finished")) {
                    System.out.println("Session finished. Saved logs in " + logDir);
                    return;
                }
                String job = stringField(state, "job");
                if (active == null && job != null && !completed.contains(job)) {
                    active = start(job, host, workerPort, flag(state, "one_thread") ? "1" : null, logDir);
                    System.out.println("Started " + job);
                }
                Thread.sleep(120);
            }
            throw new IOException("Coordinator connection timed out. Check Wi-Fi and retry.");
        } finally {
            if (active != null && active.process().isAlive()) {
                active.process().destroyForcibly();
            }
        }
    }

    private static Trial start(String job, String host, String workerPort, String threads, Path logDir) throws IOException {
        Path java = Path.of(System.getProperty("java.home"), "bin",
                System.getProperty("os.name").startsWith("Windows") ? "java.exe" : "java");
        List<String> args = new ArrayList<>(List.of(java.toString(), "-cp", System.getProperty("java.class.path"),
                "WorkerMain", host, workerPort));
        if (threads != null) {
            args.add(threads);
        }
        Path raw = Files.createTempFile(logDir, job + "-", ".worker");
        long start = System.nanoTime();
        try {
            Process child = new ProcessBuilder(args).redirectErrorStream(true).redirectOutput(raw.toFile()).start();
            return new Trial(job, child, raw, start);
        } catch (IOException failure) {
            Files.deleteIfExists(raw);
            throw failure;
        }
    }

    private static void saveLog(Path log, Trial trial, String hardware) throws IOException {
        long elapsed = System.nanoTime() - trial.start();
        int exit = trial.process().exitValue();
        try (var out = Files.newBufferedWriter(log, StandardCharsets.UTF_8, StandardOpenOption.CREATE_NEW)) {
            out.write(entry(0, "HARDWARE " + hardware));
            for (String line : new String(Files.readAllBytes(trial.raw()), StandardCharsets.UTF_8).lines().toList()) {
                out.write(entry(elapsed, line));
            }
            out.write(entry(elapsed, "PROCESS_EXIT=" + exit));
        }
        Files.delete(trial.raw());
    }

    private static String entry(long elapsed, String line) {
        return String.format(Locale.ROOT, "%s  +%.3fs  %s%n", Instant.now(), elapsed / 1e9, line);
    }

    private static String request(URI service, String token, String path, byte[] body) throws IOException {
        var connection = (HttpURLConnection) service.resolve(path).toURL().openConnection(Proxy.NO_PROXY);
        connection.setConnectTimeout(1800);
        connection.setReadTimeout(3000);
        connection.setRequestProperty("Authorization", token);
        try {
            if (body != null) {
                connection.setRequestMethod("POST");
                connection.setDoOutput(true);
                connection.setFixedLengthStreamingMode(body.length);
                try (var output = connection.getOutputStream()) {
                    output.write(body);
                }
            }
            int code = connection.getResponseCode();
            if (code != 200) {
                throw new IOException("Coordinator returned HTTP " + code);
            }
            try (var input = connection.getInputStream()) {
                return new String(input.readAllBytes(), StandardCharsets.UTF_8);
            }
        } finally {
            connection.disconnect();
        }
    }

    private static String stringField(String json, String name) {
        var match = Pattern.compile("\"" + name + "\"\\s*:\\s*\"([a-z0-9-]+)\"").matcher(json);
        return match.find() ? match.group(1) : null;
    }

    private static boolean flag(String json, String name) {
        return Pattern.compile("\"" + name + "\"\\s*:\\s*true\\b").matcher(json).find();
    }

    private static String hardware() throws InterruptedException {
        var os = ManagementFactory.getPlatformMXBean(OperatingSystemMXBean.class);
        var cores = ProcessorCount.detect();
        String host = System.getenv("COMPUTERNAME");
        if (host == null || host.isBlank()) {
            host = System.getenv("HOSTNAME");
        }
        if (host == null || host.isBlank()) {
            try {
                host = InetAddress.getLocalHost().getHostName();
            } catch (IOException unavailable) {
                host = "";
            }
        }
        String cpu = System.getenv("PROCESSOR_IDENTIFIER");
        try (var lines = Files.lines(Path.of("/proc/cpuinfo"))) {
            cpu = lines.filter(line -> line.startsWith("model name")).findFirst()
                    .map(line -> line.substring(line.indexOf(':') + 1).trim()).orElse(cpu);
        } catch (IOException unavailable) {
            // Use the platform description when procfs is unavailable.
        }
        if (cpu == null) {
            cpu = System.getProperty("os.arch");
        }
        String ram = os == null ? "" : String.format(Locale.ROOT, "%.1f GiB", os.getTotalMemorySize() / (1024d * 1024 * 1024));
        return "{\"hostname\":" + quote(host) + ",\"cpu\":" + quote(cpu) + ",\"cores\":"
                + (cores.physical() ? String.valueOf(cores.threads()) : "null") + ",\"ram\":" + quote(ram)
                + ",\"os\":" + quote(System.getProperty("os.name") + " " + System.getProperty("os.version"))
                + ",\"java\":" + quote(System.getProperty("java.version")) + "}";
    }

    private static String quote(String value) {
        return "\"" + value.replace("\\", "\\\\").replace("\"", "\\\"").replaceAll("[\\x00-\\x1f]", " ") + "\"";
    }
}
