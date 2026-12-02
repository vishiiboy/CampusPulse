package lk.ac.uom.campuspulse.http;

import java.time.Instant;
import java.util.Objects;

public record AlertEvent(
        String id,
        Type type,
        String roomId,
        String message,
        Instant timestamp,
        boolean acknowledged
) {
    public AlertEvent {
        id = requireText("id", id);
        type = Objects.requireNonNull(type, "type");
        roomId = requireText("roomId", roomId);
        message = Objects.requireNonNull(message, "message");
        timestamp = Objects.requireNonNull(timestamp, "timestamp");
    }

    private static String requireText(String field, String value) {
        Objects.requireNonNull(value, field);
        if (value.isBlank()) {
            throw new IllegalArgumentException(field + " must not be blank");
        }
        return value;
    }

    public enum Type {
        WARNING,
        INCIDENT,
        ACK
    }
}
