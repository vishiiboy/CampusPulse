package lk.ac.uom.campuspulse.core;

import java.time.Instant;
import java.util.Objects;

/**
 * One campus warning stored by the hub and announced to multicast subscribers.
 * <p>
 * This is the shared contract between modules. UDP rules and TCP incident
 * reports construct an {@code Alert}. The multicast publisher sends it.
 * HTTP serves the same object. Acknowledgement stays on TCP and is not part
 * of this record.
 */
public record Alert(
        String id,
        AlertSeverity severity,
        String room,
        String source,
        String message,
        Instant timestamp
) {
    public Alert {
        id = requireField("id", id, false);
        severity = Objects.requireNonNull(severity, "severity");
        room = requireField("room", room, false);
        source = requireField("source", source, false);
        message = requireField("message", message, true);
        timestamp = Objects.requireNonNull(timestamp, "timestamp");
    }

    private static String requireField(String label, String value, boolean allowPipe) {
        Objects.requireNonNull(value, label);
        String trimmed = value.trim();
        if (trimmed.isEmpty()) {
            throw new IllegalArgumentException(label + " must not be blank");
        }
        if (!allowPipe && trimmed.indexOf('|') >= 0) {
            throw new IllegalArgumentException(label + " must not contain '|'");
        }
        if (trimmed.indexOf('\n') >= 0 || trimmed.indexOf('\r') >= 0) {
            throw new IllegalArgumentException(label + " must be a single line");
        }
        return trimmed;
    }
}
