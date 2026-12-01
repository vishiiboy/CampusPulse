package lk.ac.uom.campuspulse.tcp;

import java.time.Instant;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.CopyOnWriteArrayList;

import static lk.ac.uom.campuspulse.tcp.TcpProtocol.*;

/**
 * Parses one protocol line and produces the reply. Has no socket code, so it can be
 * tested directly. Shared by all client handler threads, so it is thread-safe.
 */
public class CommandProcessor {

    /** Result of handling one request line. */
    public record Response(String text, boolean closeConnection) {
        static Response of(String text) {
            return new Response(text, false);
        }
    }

    private static final Map<String, double[]> THRESHOLD_LIMITS = Map.of(
            "TEMP", new double[]{0.0, 80.0},        // degrees C
            "OCCUPANCY", new double[]{1.0, 100.0}   // percent of capacity
    );

    private final IncidentRegistry registry;
    private final ConcurrentHashMap<String, Double> thresholds = new ConcurrentHashMap<>();
    private final List<TcpEventListener> listeners = new CopyOnWriteArrayList<>();

    public CommandProcessor(IncidentRegistry registry) {
        this.registry = Objects.requireNonNull(registry);
        // Demo defaults from the proposal: temperature >= 35 C or occupancy >= 90 %
        thresholds.put("TEMP", 35.0);
        thresholds.put("OCCUPANCY", 90.0);
    }

    public void addListener(TcpEventListener listener) {
        listeners.add(Objects.requireNonNull(listener));
    }

    public IncidentRegistry getRegistry() {
        return registry;
    }

    public double getThreshold(String metric) {
        return thresholds.getOrDefault(metric.toUpperCase(Locale.ROOT), Double.NaN);
    }

    public Response process(String rawLine, ClientSession session) {
        if (rawLine == null || rawLine.isBlank()) {
            return Response.of(error(ERR_BAD_ARGS, "Empty command"));
        }
        if (rawLine.length() > MAX_LINE_LENGTH) {
            return Response.of(error(ERR_TOO_LONG, "Command exceeds " + MAX_LINE_LENGTH + " characters"));
        }
        session.incrementCommands();

        String[] parts = rawLine.strip().split("\\|", -1);
        String command = parts[0].strip().toUpperCase(Locale.ROOT);

        try {
            return switch (command) {
                case HELLO -> hello(parts, session);
                case INCIDENT -> incident(rawLine.strip(), session);
                case ACK -> ack(parts, session);
                case RESOLVE -> resolve(parts, session);
                case STATUS -> status(parts);
                case LIST -> list();
                case SET_THRESHOLD -> setThreshold(parts);
                case GET_THRESHOLD -> getThresholdCmd(parts);
                case PING -> Response.of(ok("PONG", Instant.now().toString()));
                case HELP -> Response.of(ok(HELP,
                        "HELLO|staffId ; INCIDENT|room|type[|description] ; ACK|id ; RESOLVE|id ; "
                                + "STATUS|id ; LIST ; SET_THRESHOLD|TEMP/OCCUPANCY|value ; "
                                + "GET_THRESHOLD|metric ; PING ; QUIT"));
                case QUIT -> new Response(ok("BYE"), true);
                default -> Response.of(error(ERR_UNKNOWN_COMMAND, "Unknown command '" + clean(parts[0]) + "'. Type HELP"));
            };
        } catch (RuntimeException e) {
            // A bug in one command must never kill the connection thread.
            return Response.of(error(ERR_INTERNAL, e.getClass().getSimpleName() + ": " + e.getMessage()));
        }
    }

    // ---------------------------------------------------------------------

    private Response hello(String[] parts, ClientSession session) {
        if (parts.length != 2 || clean(parts[1]).isEmpty()) {
            return Response.of(error(ERR_BAD_ARGS, "Usage: HELLO|staffId"));
        }
        String staffId = clean(parts[1]);
        session.setStaffId(staffId);
        return Response.of(ok("WELCOME", staffId));
    }

    private Response incident(String line, ClientSession session) {
        // limit 4 => the free-text description may itself contain '|'
        String[] p = line.split("\\|", 4);
        if (p.length < 3) {
            return Response.of(error(ERR_BAD_ARGS, "Usage: INCIDENT|room|type[|description]"));
        }
        String room = p[1].strip().toUpperCase(Locale.ROOT);
        if (!ROOM_ID.matcher(room).matches()) {
            return Response.of(error(ERR_INVALID_ROOM, "Room must look like B201 (letter + 3 digits), got '" + clean(p[1]) + "'"));
        }
        Incident.Type type = Incident.Type.parse(p[2]);
        if (type == null) {
            return Response.of(error(ERR_INVALID_TYPE, "Type must be one of " + java.util.Arrays.toString(Incident.Type.values())));
        }
        String description = p.length == 4 ? clean(p[3]) : "";

        Incident incident = registry.reportIncident(room, type, description, session.displayName());
        listeners.forEach(l -> safely(() -> l.onIncidentReported(incident)));
        return Response.of(ok(incident.getId()));
    }

    private Response ack(String[] parts, ClientSession session) {
        if (parts.length != 2) {
            return Response.of(error(ERR_BAD_ARGS, "Usage: ACK|incidentId"));
        }
        Optional<Incident> found = registry.find(parts[1]);
        if (found.isEmpty()) {
            return Response.of(error(ERR_NOT_FOUND, "No incident/alert with id '" + clean(parts[1]) + "'"));
        }
        Incident incident = found.get();
        if (!incident.acknowledge(session.displayName())) {
            return Response.of(error(ERR_ALREADY_ACKED,
                    incident.getId() + " already " + incident.getStatus() + " by " + incident.getAcknowledgedBy()));
        }
        listeners.forEach(l -> safely(() -> l.onIncidentAcknowledged(incident)));
        return Response.of(ok("ACKED", incident.getId(), clean(session.displayName())));
    }

    private Response resolve(String[] parts, ClientSession session) {
        if (parts.length != 2) {
            return Response.of(error(ERR_BAD_ARGS, "Usage: RESOLVE|incidentId"));
        }
        Optional<Incident> found = registry.find(parts[1]);
        if (found.isEmpty()) {
            return Response.of(error(ERR_NOT_FOUND, "No incident/alert with id '" + clean(parts[1]) + "'"));
        }
        Incident incident = found.get();
        if (!incident.resolve(session.displayName())) {
            return Response.of(error(ERR_ALREADY_RESOLVED, incident.getId() + " is already resolved"));
        }
        listeners.forEach(l -> safely(() -> l.onIncidentResolved(incident)));
        return Response.of(ok("RESOLVED", incident.getId()));
    }

    private Response status(String[] parts) {
        if (parts.length != 2) {
            return Response.of(error(ERR_BAD_ARGS, "Usage: STATUS|incidentId"));
        }
        return registry.find(parts[1])
                .map(i -> Response.of(ok(i.toWireLine())))
                .orElseGet(() -> Response.of(error(ERR_NOT_FOUND, "No incident/alert with id '" + clean(parts[1]) + "'")));
    }

    private Response list() {
        List<Incident> all = registry.list();
        StringBuilder sb = new StringBuilder(ok(LIST, String.valueOf(all.size())));
        for (Incident i : all) {
            sb.append('\n').append(i.toWireLine());
        }
        return Response.of(sb.toString());
    }

    private Response setThreshold(String[] parts) {
        if (parts.length != 3) {
            return Response.of(error(ERR_BAD_ARGS, "Usage: SET_THRESHOLD|TEMP|35.0 or SET_THRESHOLD|OCCUPANCY|90"));
        }
        String metric = parts[1].strip().toUpperCase(Locale.ROOT);
        double[] limits = THRESHOLD_LIMITS.get(metric);
        if (limits == null) {
            return Response.of(error(ERR_BAD_ARGS, "Metric must be one of " + THRESHOLD_LIMITS.keySet()));
        }
        double value;
        try {
            value = Double.parseDouble(parts[2].strip());
        } catch (NumberFormatException e) {
            return Response.of(error(ERR_INVALID_VALUE, "'" + clean(parts[2]) + "' is not a number"));
        }
        if (Double.isNaN(value) || value < limits[0] || value > limits[1]) {
            return Response.of(error(ERR_INVALID_VALUE, metric + " must be between " + limits[0] + " and " + limits[1]));
        }
        thresholds.put(metric, value);
        listeners.forEach(l -> safely(() -> l.onThresholdChanged(metric, value)));
        return Response.of(ok("THRESHOLD", metric, String.valueOf(value)));
    }

    private Response getThresholdCmd(String[] parts) {
        if (parts.length != 2) {
            return Response.of(error(ERR_BAD_ARGS, "Usage: GET_THRESHOLD|TEMP"));
        }
        String metric = parts[1].strip().toUpperCase(Locale.ROOT);
        Double value = thresholds.get(metric);
        if (value == null) {
            return Response.of(error(ERR_BAD_ARGS, "Metric must be one of " + THRESHOLD_LIMITS.keySet()));
        }
        return Response.of(ok("THRESHOLD", metric, String.valueOf(value)));
    }

    /** A faulty listener (another module) must not break the TCP reply. */
    private static void safely(Runnable r) {
        try {
            r.run();
        } catch (RuntimeException e) {
            System.err.println("[TCP] Listener failed: " + e);
        }
    }
}
