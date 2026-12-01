package lk.ac.uom.campuspulse.tcp;

import lk.ac.uom.campuspulse.concurrency.ConcurrencyManager;

import java.io.IOException;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Set;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;

/**
 * Self-checking demonstration of the TCP module (Member 1). It runs real sockets on
 * localhost and checks every reply, then exits with code 0 if every check passed and 1 otherwise.
 * <pre>
 *   java -cp target/classes lk.ac.uom.campuspulse.tcp.TcpDemo
 * </pre>
 * Scenarios: incident report, validation errors, ACK by a second client, double-ACK
 * race protection, control commands, LIST, simultaneous clients, idle timeout, and
 * restarting on the same port without a bind error.
 */
public class TcpDemo {

    private static int passed;
    private static int failed;

    public static void main(String[] args) throws Exception {
        banner("CampusPulse - TCP Staff Command Service Demo (Member 1)");

        ConcurrencyManager pool = new ConcurrencyManager(6);
        CommandProcessor processor = new CommandProcessor(new IncidentRegistry());
        List<String> multicastHook = new ArrayList<>();
        processor.addListener(new TcpEventListener() {
            @Override
            public synchronized void onIncidentReported(Incident i) {
                multicastHook.add(i.getId());
            }
        });

        TcpCommandServer server = new TcpCommandServer(0, pool, processor);  // 0 = any free port
        server.start();
        int port = server.getPort();

        // ------------------------------------------------------------------
        section("1. Connect, identify, and report an incident");
        try (StaffClient a = new StaffClient("localhost", port)) {
            check("greeting received", a.getGreeting().startsWith("OK|CAMPUSPULSE-TCP"));
            expect(a, "HELLO|staff-01", "OK|WELCOME|staff-01");
            expect(a, "INCIDENT|B201|SMOKE|Smoke near fume hood", "OK|INCIDENT-001");
            expect(a, "STATUS|INCIDENT-001", "OK|INCIDENT-001|B201|SMOKE|CRITICAL|OPEN|-|");
            check("listener (multicast hook) notified", multicastHook.contains("INCIDENT-001"));

            section("2. Invalid input gets a structured ERROR and the connection stays open");
            expect(a, "INCIDENT|B201", "ERROR|BAD_ARGS|");
            expect(a, "INCIDENT|lab-1|SMOKE", "ERROR|INVALID_ROOM|");
            expect(a, "INCIDENT|B201|ALIENS", "ERROR|INVALID_TYPE|");
            expect(a, "REBOOT", "ERROR|UNKNOWN_COMMAND|");
            expect(a, "SET_THRESHOLD|TEMP|hot", "ERROR|INVALID_VALUE|");
            expect(a, "PING", "OK|PONG|");
        }

        // ------------------------------------------------------------------
        section("3. A different staff client acknowledges it");
        try (StaffClient b = new StaffClient("localhost", port)) {
            expect(b, "HELLO|staff-02", "OK|WELCOME|staff-02");
            expect(b, "ACK|INCIDENT-001", "OK|ACKED|INCIDENT-001|staff-02");
            expect(b, "ACK|INCIDENT-001", "ERROR|ALREADY_ACKED|");
            expect(b, "ACK|INCIDENT-999", "ERROR|NOT_FOUND|");

            section("4. Room-control commands");
            expect(b, "SET_THRESHOLD|TEMP|33.5", "OK|THRESHOLD|TEMP|33.5");
            expect(b, "GET_THRESHOLD|TEMP", "OK|THRESHOLD|TEMP|33.5");
            expect(b, "SET_THRESHOLD|OCCUPANCY|150", "ERROR|INVALID_VALUE|");

            section("5. System alert raised by another module, acknowledged over TCP");
            Incident alert = processor.getRegistry().raiseAlert("C305", Incident.Type.HEAT,
                    Incident.Severity.WARNING, "UDP Sensor Rule", "Temperature 36.1C above threshold");
            expect(b, "ACK|" + alert.getId(), "OK|ACKED|" + alert.getId() + "|staff-02");
            expect(b, "RESOLVE|INCIDENT-001", "OK|RESOLVED|INCIDENT-001");

            String list = b.send("LIST");
            System.out.println("   LIST -> " + list.replace("\n", "\n           "));
            check("LIST returns 2 records", list.startsWith("OK|LIST|2") && list.split("\n").length == 3);
            expect(b, "QUIT", "OK|BYE");
        }

        // ------------------------------------------------------------------
        section("6. Simultaneous clients: 5 staff report at the same moment");
        int n = 5;
        CountDownLatch ready = new CountDownLatch(n);
        CountDownLatch go = new CountDownLatch(1);
        Set<String> ids = java.util.Collections.synchronizedSet(new HashSet<>());
        AtomicInteger errors = new AtomicInteger();
        List<Thread> threads = new ArrayList<>();
        String[] rooms = {"A102", "C305", "L101", "E402", "S105"};
        for (int i = 0; i < n; i++) {
            final int k = i;
            Thread t = new Thread(() -> {
                try (StaffClient c = new StaffClient("localhost", port)) {
                    c.send("HELLO|staff-1" + k);
                    ready.countDown();
                    go.await();                                // release all at once
                    String r = c.send("INCIDENT|" + rooms[k] + "|POWER|Outage " + k);
                    System.out.println("   staff-1" + k + " -> " + r);
                    if (r.startsWith("OK|INCIDENT-")) ids.add(r.substring(3)); else errors.incrementAndGet();
                } catch (Exception e) {
                    errors.incrementAndGet();
                    System.out.println("   staff-1" + k + " failed: " + e);
                }
            }, "demo-client-" + k);
            threads.add(t);
            t.start();
        }
        ready.await(5, TimeUnit.SECONDS);
        check("all 5 clients connected concurrently (active=" + server.getActiveClientCount() + ")",
                server.getActiveClientCount() == n);
        go.countDown();
        for (Thread t : threads) t.join(5000);
        check("5 replies, 5 unique incident IDs, no errors", ids.size() == n && errors.get() == 0);
        check("registry holds 7 records (no lost updates)", processor.getRegistry().size() == 7);

        // ------------------------------------------------------------------
        section("7. Idle timeout frees the worker thread");
        server.setIdleTimeoutMillis(700);
        try (StaffClient idle = new StaffClient("localhost", port)) {
            Thread.sleep(1200);
            String line;
            try {
                line = idle.send("PING");
            } catch (IOException e) {
                line = "closed";
            }
            System.out.println("   after idle -> " + line);
            check("server closed the idle connection", line.startsWith("ERROR|TIMEOUT") || line.equals("closed"));
        }
        server.setIdleTimeoutMillis(5 * 60 * 1000);

        // ------------------------------------------------------------------
        section("8. Stop and restart on the same port (no 'Address already in use')");
        System.out.println("   status before stop: " + server.getStatus());
        server.stop();
        TcpCommandServer again = new TcpCommandServer(port, pool, processor);
        try {
            again.start();
            try (StaffClient c = new StaffClient("localhost", port)) {
                expect(c, "STATUS|INCIDENT-001", "OK|INCIDENT-001|B201|SMOKE|CRITICAL|RESOLVED|staff-02|");
            }
            check("restarted on port " + port, true);
        } catch (IOException e) {
            check("restart on port " + port + " failed: " + e.getMessage(), false);
        } finally {
            again.stop();
        }

        pool.shutdownGracefully();
        banner(String.format("Result: %d passed, %d failed", passed, failed));
        System.exit(failed == 0 ? 0 : 1);
    }

    // ---------------------------------------------------------------------

    private static void expect(StaffClient c, String command, String expectedPrefix) throws IOException {
        String reply = c.send(command);
        boolean ok = reply.startsWith(expectedPrefix);
        System.out.printf("   %-44s -> %s%n", command, reply);
        check("expected '" + expectedPrefix + "'", ok);
    }

    private static void check(String what, boolean ok) {
        if (ok) {
            passed++;
        } else {
            failed++;
            System.out.println("   !! FAIL: " + what);
        }
        if (ok && !what.startsWith("expected")) {
            System.out.println("   ok: " + what);
        }
    }

    private static void section(String title) {
        System.out.println("\n--- " + title + " ---");
    }

    private static void banner(String text) {
        System.out.println("=".repeat(78));
        System.out.println("  " + text);
        System.out.println("=".repeat(78));
    }
}
