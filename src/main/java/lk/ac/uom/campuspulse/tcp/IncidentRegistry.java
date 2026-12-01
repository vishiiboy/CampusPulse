package lk.ac.uom.campuspulse.tcp;

import java.time.Instant;
import java.util.Comparator;
import java.util.List;
import java.util.Locale;
import java.util.Optional;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.atomic.AtomicLong;

/**
 * Thread-safe in-memory store of incidents and acknowledgeable alerts.
 * <p>
 * Many TCP client handlers run on different pool threads at the same time, so:
 * <ul>
 *   <li>IDs come from an {@link AtomicLong}, so two simultaneous reports never share an ID.</li>
 *   <li>Incidents live in a {@link ConcurrentHashMap}.</li>
 *   <li>State transitions (ACK / RESOLVE) are synchronized on the incident itself.</li>
 * </ul>
 * When the team's shared {@code core} state service exists, this class can delegate to it
 * (or be replaced by it) without changing the TCP protocol code.
 */
public class IncidentRegistry {

    public static final String STAFF_PREFIX = "INCIDENT-";
    public static final String ALERT_PREFIX = "ALT-";

    private final ConcurrentHashMap<String, Incident> incidents = new ConcurrentHashMap<>();
    private final AtomicLong incidentSeq = new AtomicLong(0);
    private final AtomicLong alertSeq = new AtomicLong(1000);
    private final AtomicLong order = new AtomicLong(0);

    /** Records an incident reported by a staff member over TCP. IDs: INCIDENT-001, INCIDENT-002, ... */
    public Incident reportIncident(String room, Incident.Type type, String description, String reportedBy) {
        String id = String.format("%s%03d", STAFF_PREFIX, incidentSeq.incrementAndGet());
        String message = (description == null || description.isBlank())
                ? "Staff incident reported: " + type.name() + " in " + room
                : "Staff incident reported: " + description.strip();
        return store(new Incident(id, order.incrementAndGet(), room, type, type.defaultSeverity(),
                "TCP Staff Report", message, reportedBy, Instant.now()));
    }

    /**
     * Integration hook for other modules (e.g. Member 2's warning rule) so that a
     * system-generated alert can be acknowledged by staff over TCP. IDs: ALT-1001, ...
     */
    public Incident raiseAlert(String room, Incident.Type type, Incident.Severity severity,
                               String source, String message) {
        String id = ALERT_PREFIX + alertSeq.incrementAndGet();
        return store(new Incident(id, order.incrementAndGet(), room, type, severity,
                source, message, "system", Instant.now()));
    }

    public Optional<Incident> find(String id) {
        if (id == null) {
            return Optional.empty();
        }
        return Optional.ofNullable(incidents.get(id.strip().toUpperCase(Locale.ROOT)));
    }

    /** Snapshot of all incidents, oldest first. */
    public List<Incident> list() {
        return incidents.values().stream()
                .sorted(Comparator.comparingLong(Incident::getSequence))
                .toList();
    }

    public int size() {
        return incidents.size();
    }

    public long openCount() {
        return incidents.values().stream().filter(i -> !i.isAcknowledged()).count();
    }

    private Incident store(Incident incident) {
        incidents.put(incident.getId(), incident);
        return incident;
    }
}
