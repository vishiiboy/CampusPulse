package lk.ac.uom.campuspulse.tcp;

import java.time.Instant;
import java.util.Locale;

/**
 * An incident reported by staff over TCP, or a system alert raised by another module
 * (for example the UDP warning rule) that staff can acknowledge over TCP.
 * <p>
 * The fields mirror the alert shape used by the dashboard ({@code js/api.js}):
 * id, severity, source, room, message, timestamp, acknowledged, acknowledgedBy.
 * <p>
 * Identity fields are immutable. The lifecycle fields (status / acknowledgedBy) are
 * changed only through synchronized methods, so two staff clients racing to ACK the
 * same incident cannot both succeed.
 */
public final class Incident {

    public enum Status { OPEN, ACKNOWLEDGED, RESOLVED }

    public enum Severity { CRITICAL, WARNING, INFO }

    /** Incident types staff may report, with the dashboard severity each maps to. */
    public enum Type {
        FIRE(Severity.CRITICAL),
        SMOKE(Severity.CRITICAL),
        MEDICAL(Severity.CRITICAL),
        SECURITY(Severity.WARNING),
        POWER(Severity.WARNING),
        HEAT(Severity.WARNING),
        OCCUPANCY(Severity.WARNING),
        OTHER(Severity.INFO);

        private final Severity defaultSeverity;

        Type(Severity defaultSeverity) {
            this.defaultSeverity = defaultSeverity;
        }

        public Severity defaultSeverity() {
            return defaultSeverity;
        }

        /** Parses a type name case-insensitively; returns null if unknown. */
        public static Type parse(String raw) {
            if (raw == null) {
                return null;
            }
            try {
                return Type.valueOf(raw.strip().toUpperCase(Locale.ROOT));
            } catch (IllegalArgumentException e) {
                return null;
            }
        }
    }

    private final String id;
    private final long sequence;
    private final String room;
    private final Type type;
    private final Severity severity;
    private final String source;
    private final String message;
    private final String reportedBy;
    private final Instant timestamp;

    private Status status = Status.OPEN;
    private String acknowledgedBy;
    private Instant acknowledgedAt;

    Incident(String id, long sequence, String room, Type type, Severity severity,
             String source, String message, String reportedBy, Instant timestamp) {
        this.id = id;
        this.sequence = sequence;
        this.room = room;
        this.type = type;
        this.severity = severity;
        this.source = source;
        this.message = message;
        this.reportedBy = reportedBy;
        this.timestamp = timestamp;
    }

    /** @return true if this call moved the incident from OPEN to ACKNOWLEDGED. */
    synchronized boolean acknowledge(String staff) {
        if (status != Status.OPEN) {
            return false;
        }
        status = Status.ACKNOWLEDGED;
        acknowledgedBy = staff;
        acknowledgedAt = Instant.now();
        return true;
    }

    /** @return true if this call moved the incident to RESOLVED. Resolving also implies acknowledgment. */
    synchronized boolean resolve(String staff) {
        if (status == Status.RESOLVED) {
            return false;
        }
        if (acknowledgedBy == null) {
            acknowledgedBy = staff;
            acknowledgedAt = Instant.now();
        }
        status = Status.RESOLVED;
        return true;
    }

    public String getId() { return id; }
    long getSequence() { return sequence; }
    public String getRoom() { return room; }
    public Type getType() { return type; }
    public Severity getSeverity() { return severity; }
    public String getSource() { return source; }
    public String getMessage() { return message; }
    public String getReportedBy() { return reportedBy; }
    public Instant getTimestamp() { return timestamp; }

    public synchronized Status getStatus() { return status; }
    public synchronized boolean isAcknowledged() { return status != Status.OPEN; }
    public synchronized String getAcknowledgedBy() { return acknowledgedBy; }
    public synchronized Instant getAcknowledgedAt() { return acknowledgedAt; }

    /** One-line wire form: id|room|type|severity|status|acknowledgedBy|message */
    public synchronized String toWireLine() {
        return String.join(TcpProtocol.SEPARATOR,
                id, room, type.name(), severity.name(), status.name(),
                acknowledgedBy == null ? "-" : TcpProtocol.clean(acknowledgedBy),
                TcpProtocol.clean(message));
    }

    @Override
    public synchronized String toString() {
        return "Incident[" + toWireLine() + "]";
    }
}
