package lk.ac.uom.campuspulse.http;

import org.junit.jupiter.api.Test;

import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.TimeUnit;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

class CampusHttpServerTest {
    private static final HttpClient CLIENT = HttpClient.newHttpClient();

    @Test
    void healthRoomsAndDashboardReturnExpectedContent() throws Exception {
        try (CampusHttpServer server = new CampusHttpServer(new TestProvider())) {
            server.start();
            HttpResponse<String> health = get(server, "/api/health");
            assertEquals(200, health.statusCode());
            assertTrue(health.body().contains("\"status\":\"UP\""));
            assertTrue(health.headers().firstValue("Content-Type").orElse("")
                    .startsWith("application/json; charset=utf-8"));
            assertEquals("*", health.headers().firstValue("Access-Control-Allow-Origin").orElse(""));
            assertEquals("no-store", health.headers().firstValue("Cache-Control").orElse(""));

            HttpResponse<String> rooms = get(server, "/api/rooms");
            assertEquals(200, rooms.statusCode());
            assertTrue(rooms.body().contains("\"count\":1"));
            assertTrue(rooms.body().contains("\"roomId\":\"B201\""));

            HttpResponse<String> dashboard = get(server, "/");
            assertEquals(200, dashboard.statusCode());
            assertTrue(dashboard.body().contains("<title>CampusPulse"));
            assertTrue(dashboard.headers().firstValue("Content-Type").orElse("")
                    .startsWith("text/html; charset=utf-8"));
        }
    }

    @Test
    void emptyProviderReturnsEmptyArraysAndZeroCounts() throws Exception {
        MonitoringDataProvider emptyProvider = new MonitoringDataProvider() {
            @Override
            public List<RoomSnapshot> getRooms() {
                return List.of();
            }

            @Override
            public List<AlertEvent> getRecentAlerts(int limit) {
                return List.of();
            }

            @Override
            public HealthInfo getHealth() {
                return new HealthInfo("UP", 0, 0, 0, Instant.now());
            }
        };
        try (CampusHttpServer server = new CampusHttpServer(emptyProvider)) {
            server.start();
            assertTrue(get(server, "/api/rooms").body().contains("\"count\":0,\"rooms\":[]"));
            assertTrue(get(server, "/api/alerts").body().contains("\"count\":0,\"alerts\":[]"));
        }
    }

    @Test
    void alertsHonorLimitAndRejectInvalidLimit() throws Exception {
        try (CampusHttpServer server = new CampusHttpServer(new TestProvider())) {
            server.start();
            HttpResponse<String> limited = get(server, "/api/alerts?limit=1");
            assertEquals(200, limited.statusCode());
            assertTrue(limited.body().contains("\"count\":1"));
            assertTrue(limited.body().contains("\"id\":\"A1\""));
            assertTrue(!limited.body().contains("\"id\":\"A2\""));

            HttpResponse<String> invalid = get(server, "/api/alerts?limit=many");
            assertEquals(400, invalid.statusCode());
            assertTrue(invalid.body().contains("\"error\""));
        }
    }

    @Test
    void unknownPathsAndUnsupportedMethodsReturnExpectedStatus() throws Exception {
        try (CampusHttpServer server = new CampusHttpServer(new TestProvider())) {
            server.start();
            HttpResponse<String> missing = get(server, "/not-a-route");
            assertEquals(404, missing.statusCode());
            assertTrue(missing.body().contains("\"error\":\"Not found\""));

            HttpRequest post = HttpRequest.newBuilder(uri(server, "/api/rooms"))
                    .POST(HttpRequest.BodyPublishers.noBody()).build();
            HttpResponse<String> method = CLIENT.send(post, HttpResponse.BodyHandlers.ofString());
            assertEquals(405, method.statusCode());
            assertEquals("GET, OPTIONS", method.headers().firstValue("Allow").orElse(""));
        }
    }

    @Test
    void alertMessagesAreSafelyEscapedAsJson() throws Exception {
        String message = "quotes \" and slash \\ and newline\nnext";
        MonitoringDataProvider provider = new TestProvider() {
            @Override
            public List<AlertEvent> getRecentAlerts(int limit) {
                return List.of(new AlertEvent("ESC", AlertEvent.Type.WARNING, "B201",
                        message, Instant.EPOCH, false));
            }
        };
        try (CampusHttpServer server = new CampusHttpServer(provider)) {
            server.start();
            String body = get(server, "/api/alerts").body();
            assertTrue(body.contains("\"message\":\"quotes \\\" and slash \\\\ and newline\\nnext\""));
        }
    }

    @Test
    void stopAndStartAgainReusesTheSamePort() throws Exception {
        CampusHttpServer server = new CampusHttpServer(0, new TestProvider());
        try {
            server.start();
            int port = server.getPort();
            assertEquals(200, get(server, "/api/health").statusCode());
            server.stop();
            server.start();
            assertEquals(port, server.getPort());
            assertEquals(200, get(server, "/api/health").statusCode());
        } finally {
            server.stop();
        }
    }

    @Test
    void concurrentRequestsRemainSuccessfulWhileMockProviderUpdates() throws Exception {
        try (MockDataProvider provider = new MockDataProvider();
             CampusHttpServer server = new CampusHttpServer(provider)) {
            server.start();
            TimeUnit.MILLISECONDS.sleep(1100);
            List<CompletableFuture<HttpResponse<String>>> requests = new ArrayList<>();
            for (int index = 0; index < 50; index++) {
                HttpRequest request = HttpRequest.newBuilder(uri(server, "/api/rooms")).GET().build();
                requests.add(CLIENT.sendAsync(request, HttpResponse.BodyHandlers.ofString()));
            }
            CompletableFuture.allOf(requests.toArray(CompletableFuture[]::new)).join();
            for (CompletableFuture<HttpResponse<String>> request : requests) {
                assertEquals(200, request.get(5, TimeUnit.SECONDS).statusCode());
            }
        }
    }

    private static HttpResponse<String> get(CampusHttpServer server, String path) throws Exception {
        HttpRequest request = HttpRequest.newBuilder(uri(server, path)).GET().build();
        return CLIENT.send(request, HttpResponse.BodyHandlers.ofString());
    }

    private static URI uri(CampusHttpServer server, String path) {
        return URI.create("http://localhost:" + server.getPort() + path);
    }

    private static class TestProvider implements MonitoringDataProvider {
        @Override
        public List<RoomSnapshot> getRooms() {
            return List.of(new RoomSnapshot("B201", 23.5, 65,
                    RoomSnapshot.Status.NORMAL, Instant.EPOCH, 1));
        }

        @Override
        public List<AlertEvent> getRecentAlerts(int limit) {
            return List.of(
                    new AlertEvent("A1", AlertEvent.Type.WARNING, "B201", "Warm room", Instant.EPOCH, false),
                    new AlertEvent("A2", AlertEvent.Type.INCIDENT, "A101", "Staff report", Instant.EPOCH, true)
            ).subList(0, Math.min(limit, 2));
        }

        @Override
        public HealthInfo getHealth() {
            return new HealthInfo("UP", 12, 1, 2, Instant.EPOCH);
        }
    }
}
