package coordinator;

import com.sun.net.httpserver.HttpExchange;
import com.sun.net.httpserver.HttpServer;

import java.io.IOException;
import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import java.util.StringJoiner;

public final class WebDashboard implements AutoCloseable {
    private final HttpServer server;
    private final Dashboard dashboard;

    public WebDashboard(CoordinatorListener coordinator) throws IOException {
        server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        dashboard = new Dashboard(coordinator, false);
        server.createContext("/", this::handleRequest);
        server.start();
    }

    public String url() {
        return "http://127.0.0.1:" + server.getAddress().getPort() + "/";
    }

    public void finish() {
        dashboard.close();
    }

    private void handleRequest(HttpExchange exchange) throws IOException {
        try (exchange) {
            if (!"GET".equals(exchange.getRequestMethod())) {
                exchange.getResponseHeaders().set("Allow", "GET");
                respond(exchange, 405, "text/plain", "Method not allowed");
                return;
            }
            switch (exchange.getRequestURI().getPath()) {
                case "/" -> respond(exchange, 200, "text/html", DashboardPage.HTML);
                case "/api/status" -> respond(exchange, 200, "application/json", statusJson(dashboard.reading()));
                default -> respond(exchange, 404, "text/plain", "Not found");
            }
        }
    }

    private static void respond(HttpExchange exchange, int status, String type, String body) throws IOException {
        byte[] bytes = body.getBytes(StandardCharsets.UTF_8);
        exchange.getResponseHeaders().set("Content-Type", type + "; charset=utf-8");
        exchange.getResponseHeaders().set("Cache-Control", "no-store");
        exchange.sendResponseHeaders(status, bytes.length);
        exchange.getResponseBody().write(bytes);
    }

    static String statusJson(Dashboard.Reading reading) {
        Dashboard.Snapshot snapshot = reading.snapshot();
        StringJoiner workers = new StringJoiner(",", "[", "]");
        for (Dashboard.WorkerReading entry : reading.workers()) {
            Dashboard.WorkerStatus worker = entry.worker();
            workers.add("""
                    {"id":"%s","ip":%s,"device":%s,"activeCores":%s,"threads":%s,
                     "state":%s,"heartbeatSeconds":%s,"hashesPerSecond":%s}
                    """.formatted(worker.id(), quote(worker.ip()), quote(worker.deviceType()), worker.activeCores(),
                    worker.configuredThreads(), quote(worker.state()), worker.heartbeatAge() / 1_000_000_000.0,
                    entry.hashesPerSecond()));
        }
        return """
                {"status":%s,"searched":"%s","keyspace":"%s","hashesPerSecond":%s,"workers":%s}
                """.formatted(quote(snapshot.status()), snapshot.searched(), snapshot.keyspace(),
                reading.hashesPerSecond(), workers);
    }

    private static String quote(String value) {
        return '"' + value.replace("\\", "\\\\").replace("\"", "\\\"")
                .replaceAll("[\\x00-\\x1f]", "?") + '"';
    }

    @Override
    public void close() {
        server.stop(0);
        dashboard.close();
    }
}
