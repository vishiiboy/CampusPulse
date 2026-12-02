package lk.ac.uom.campuspulse.http;

import com.sun.net.httpserver.HttpExchange;
import com.sun.net.httpserver.HttpServer;

import java.io.IOException;
import java.io.InputStream;
import java.net.InetSocketAddress;
import java.net.URLDecoder;
import java.nio.charset.StandardCharsets;
import java.nio.file.Path;
import java.time.Instant;
import java.util.List;
import java.util.Objects;
import java.util.concurrent.ArrayBlockingQueue;
import java.util.concurrent.ThreadFactory;
import java.util.concurrent.ThreadPoolExecutor;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.logging.Level;
import java.util.logging.Logger;

/**
 * Small JDK-only HTTP API and static dashboard server.
 */
public final class CampusHttpServer implements AutoCloseable {
    private static final Logger LOGGER = Logger.getLogger(CampusHttpServer.class.getName());
    private static final int DEFAULT_PORT = 8080;
    private static final int WORKER_COUNT = Math.max(4,
            Math.min(16, Runtime.getRuntime().availableProcessors()));
    private static final int QUEUE_CAPACITY = 128;
    private static final String ALLOW_HEADER = "GET, OPTIONS";

    private final MonitoringDataProvider dataProvider;
    private int port;
    private HttpServer server;
    private ThreadPoolExecutor executor;

    public CampusHttpServer(MonitoringDataProvider dataProvider) {
        this(Integer.getInteger("campuspulse.http.port", DEFAULT_PORT), dataProvider);
    }

    public CampusHttpServer(int port, MonitoringDataProvider dataProvider) {
        if (port < 0 || port > 65535) {
            throw new IllegalArgumentException("port must be between 0 and 65535");
        }
        this.port = port;
        this.dataProvider = Objects.requireNonNull(dataProvider, "dataProvider");
    }

    public synchronized void start() throws IOException {
        if (server != null) {
            throw new IllegalStateException("HTTP server is already running");
        }
        ThreadPoolExecutor newExecutor = new ThreadPoolExecutor(
                WORKER_COUNT,
                WORKER_COUNT,
                0L,
                TimeUnit.MILLISECONDS,
                new ArrayBlockingQueue<>(QUEUE_CAPACITY),
                new HttpThreadFactory(),
                new ThreadPoolExecutor.CallerRunsPolicy());
        HttpServer newServer;
        try {
            newServer = HttpServer.create(new InetSocketAddress(port), 0);
            newServer.createContext("/", this::handleRequest);
            newServer.setExecutor(newExecutor);
            newServer.start();
        } catch (IOException | RuntimeException exception) {
            newExecutor.shutdownNow();
            throw exception;
        }
        server = newServer;
        executor = newExecutor;
        port = newServer.getAddress().getPort();
    }

    public synchronized int getPort() {
        if (server == null) {
            throw new IllegalStateException("HTTP server is not running");
        }
        return server.getAddress().getPort();
    }

    public synchronized void stop() {
        if (server == null) {
            return;
        }
        HttpServer stoppingServer = server;
        ThreadPoolExecutor stoppingExecutor = executor;
        server = null;
        executor = null;
        stoppingServer.stop(0);
        stoppingExecutor.shutdown();
        try {
            if (!stoppingExecutor.awaitTermination(5, TimeUnit.SECONDS)) {
                stoppingExecutor.shutdownNow();
                stoppingExecutor.awaitTermination(2, TimeUnit.SECONDS);
            }
        } catch (InterruptedException exception) {
            stoppingExecutor.shutdownNow();
            Thread.currentThread().interrupt();
        }
    }

    @Override
    public void close() {
        stop();
    }

    private void handleRequest(HttpExchange exchange) {
        long startedAt = System.nanoTime();
        int status = 500;
        exchange.getResponseHeaders().set("Access-Control-Allow-Origin", "*");
        exchange.getResponseHeaders().set("Access-Control-Allow-Methods", ALLOW_HEADER);
        exchange.getResponseHeaders().set("Access-Control-Allow-Headers", "Content-Type");
        try {
            status = dispatch(exchange);
        } catch (Exception exception) {
            LOGGER.log(Level.WARNING, "HTTP request failed: " + exchange.getRequestURI().getPath(), exception);
            try {
                status = sendError(exchange, 500, "Internal server error");
            } catch (IOException writeException) {
                LOGGER.log(Level.FINE, "Could not return HTTP error response", writeException);
            }
        } finally {
            long durationMillis = TimeUnit.NANOSECONDS.toMillis(System.nanoTime() - startedAt);
            String client = exchange.getRemoteAddress() == null
                    ? "unknown" : exchange.getRemoteAddress().toString();
            LOGGER.info(String.format("%s protocol=HTTP method=%s path=%s status=%d client=%s durationMs=%d",
                    Instant.now(), exchange.getRequestMethod(), exchange.getRequestURI().getPath(),
                    status, client, durationMillis));
            exchange.close();
        }
    }

    private int dispatch(HttpExchange exchange) throws IOException {
        String path = exchange.getRequestURI().getPath();
        boolean apiRequest = path.startsWith("/api/");
        if (apiRequest) {
            exchange.getResponseHeaders().set("Cache-Control", "no-store");
        }

        if ("OPTIONS".equalsIgnoreCase(exchange.getRequestMethod())) {
            exchange.getResponseHeaders().set("Allow", ALLOW_HEADER);
            exchange.sendResponseHeaders(204, -1);
            return 204;
        }
        if (!"GET".equalsIgnoreCase(exchange.getRequestMethod())) {
            exchange.getResponseHeaders().set("Allow", ALLOW_HEADER);
            return sendError(exchange, 405, "Method not allowed");
        }
        return switch (path) {
            case "/api/rooms" -> sendJson(exchange, 200, roomsJson());
            case "/api/alerts" -> alertsResponse(exchange);
            case "/api/health" -> sendJson(exchange, 200, healthJson());
            default -> path.startsWith("/api/")
                    ? sendError(exchange, 404, "Not found")
                    : serveStatic(exchange, path);
        };
    }

    private String roomsJson() {
        List<RoomSnapshot> rooms = safeRooms();
        StringBuilder json = new StringBuilder("{\"count\":")
                .append(rooms.size()).append(",\"rooms\":[");
        for (int index = 0; index < rooms.size(); index++) {
            if (index > 0) {
                json.append(',');
            }
            RoomSnapshot room = rooms.get(index);
            json.append("{\"roomId\":").append(JsonWriter.string(room.roomId()))
                    .append(",\"temperature\":").append(room.temperature())
                    .append(",\"occupancy\":").append(room.occupancy())
                    .append(",\"status\":").append(JsonWriter.string(room.status().name()))
                    .append(",\"lastUpdated\":").append(JsonWriter.string(room.lastUpdated().toString()))
                    .append(",\"sequence\":").append(room.sequence()).append('}');
        }
        return json.append("]}").toString();
    }

    private int alertsResponse(HttpExchange exchange) throws IOException {
        int limit;
        try {
            limit = parseLimit(exchange.getRequestURI().getRawQuery());
        } catch (IllegalArgumentException exception) {
            return sendError(exchange, 400, exception.getMessage());
        }
        List<AlertEvent> alerts = safeAlerts(limit);
        StringBuilder json = new StringBuilder("{\"count\":")
                .append(alerts.size()).append(",\"alerts\":[");
        for (int index = 0; index < alerts.size(); index++) {
            if (index > 0) {
                json.append(',');
            }
            AlertEvent alert = alerts.get(index);
            json.append("{\"id\":").append(JsonWriter.string(alert.id()))
                    .append(",\"type\":").append(JsonWriter.string(alert.type().name()))
                    .append(",\"roomId\":").append(JsonWriter.string(alert.roomId()))
                    .append(",\"message\":").append(JsonWriter.string(alert.message()))
                    .append(",\"timestamp\":").append(JsonWriter.string(alert.timestamp().toString()))
                    .append(",\"acknowledged\":").append(alert.acknowledged()).append('}');
        }
        return sendJson(exchange, 200, json.append("]}").toString());
    }

    private String healthJson() {
        HealthInfo health = dataProvider.getHealth();
        if (health == null) {
            health = new HealthInfo("UP", 0, safeRooms().size(), safeAlerts(100).size(), Instant.now());
        }
        return "{\"status\":" + JsonWriter.string(health.status())
                + ",\"uptimeSeconds\":" + health.uptimeSeconds()
                + ",\"activeRooms\":" + health.activeRooms()
                + ",\"alertCount\":" + health.alertCount()
                + ",\"timestamp\":" + JsonWriter.string(health.timestamp().toString()) + "}";
    }

    private List<RoomSnapshot> safeRooms() {
        List<RoomSnapshot> provided = dataProvider.getRooms();
        return provided == null ? List.of() : provided.stream().filter(Objects::nonNull).toList();
    }

    private List<AlertEvent> safeAlerts(int limit) {
        List<AlertEvent> provided = dataProvider.getRecentAlerts(limit);
        return provided == null ? List.of() : provided.stream().filter(Objects::nonNull).limit(limit).toList();
    }

    private static int parseLimit(String rawQuery) {
        int limit = 20;
        if (rawQuery == null || rawQuery.isEmpty()) {
            return limit;
        }
        boolean found = false;
        for (String part : rawQuery.split("&")) {
            String[] pair = part.split("=", 2);
            String name;
            String value;
            try {
                name = URLDecoder.decode(pair[0], StandardCharsets.UTF_8);
                value = pair.length == 2 ? URLDecoder.decode(pair[1], StandardCharsets.UTF_8) : "";
            } catch (IllegalArgumentException exception) {
                throw new IllegalArgumentException("Invalid limit parameter");
            }
            if ("limit".equals(name)) {
                if (found) {
                    throw new IllegalArgumentException("Invalid limit parameter");
                }
                found = true;
                try {
                    limit = Integer.parseInt(value);
                } catch (NumberFormatException exception) {
                    throw new IllegalArgumentException("Invalid limit parameter");
                }
            }
        }
        return Math.max(1, Math.min(100, limit));
    }

    private int serveStatic(HttpExchange exchange, String requestPath) throws IOException {
        String resourcePath = requestPath.equals("/") ? "index.html" : requestPath.substring(1);
        if (resourcePath.indexOf('\\') >= 0 || resourcePath.indexOf('\0') >= 0) {
            return sendError(exchange, 404, "Not found");
        }
        Path normalized = Path.of(resourcePath).normalize();
        if (normalized.isAbsolute() || normalized.startsWith("..")) {
            return sendError(exchange, 404, "Not found");
        }
        String classpathPath = "web/" + normalized.toString().replace('\\', '/');
        try (InputStream resource = getClass().getClassLoader().getResourceAsStream(classpathPath)) {
            if (resource == null) {
                return sendError(exchange, 404, "Not found");
            }
            byte[] body = resource.readAllBytes();
            exchange.getResponseHeaders().set("Content-Type", contentType(classpathPath));
            exchange.sendResponseHeaders(200, body.length);
            exchange.getResponseBody().write(body);
            return 200;
        }
    }

    private static String contentType(String path) {
        if (path.endsWith(".html")) {
            return "text/html; charset=utf-8";
        }
        if (path.endsWith(".css")) {
            return "text/css; charset=utf-8";
        }
        if (path.endsWith(".js")) {
            return "text/javascript; charset=utf-8";
        }
        if (path.endsWith(".svg")) {
            return "image/svg+xml";
        }
        return "application/octet-stream";
    }

    private static int sendError(HttpExchange exchange, int status, String message) throws IOException {
        return sendJson(exchange, status, "{\"error\":" + JsonWriter.string(message) + "}");
    }

    private static int sendJson(HttpExchange exchange, int status, String body) throws IOException {
        byte[] bytes = body.getBytes(StandardCharsets.UTF_8);
        exchange.getResponseHeaders().set("Content-Type", "application/json; charset=utf-8");
        exchange.sendResponseHeaders(status, bytes.length);
        exchange.getResponseBody().write(bytes);
        return status;
    }

    private static final class HttpThreadFactory implements ThreadFactory {
        private final AtomicInteger threadNumber = new AtomicInteger();

        @Override
        public Thread newThread(Runnable task) {
            Thread thread = new Thread(task, "campuspulse-http-" + threadNumber.incrementAndGet());
            thread.setDaemon(false);
            return thread;
        }
    }
}
