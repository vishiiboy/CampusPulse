package lk.ac.uom.campuspulse.http;

import java.time.Instant;
import java.util.Objects;

public record RoomSnapshot(
        String roomId,
        double temperature,
        Double occupancy,
        Status status,
        Instant lastUpdated,
        long sequence
) {
    /** Backward-compatible constructor for providers that have occupancy data. */
    public RoomSnapshot(String roomId, double temperature, double occupancy,
                        Status status, Instant lastUpdated, long sequence) {
        this(roomId, temperature, Double.valueOf(occupancy), status, lastUpdated, sequence);
    }

    public RoomSnapshot {
        roomId = Objects.requireNonNull(roomId, "roomId");
        status = Objects.requireNonNull(status, "status");
        lastUpdated = Objects.requireNonNull(lastUpdated, "lastUpdated");
        if (roomId.isBlank()) {
            throw new IllegalArgumentException("roomId must not be blank");
        }
        if (!Double.isFinite(temperature)) {
            throw new IllegalArgumentException("temperature must be finite");
        }
        if (occupancy != null && (!Double.isFinite(occupancy) || occupancy < 0 || occupancy > 100)) {
            throw new IllegalArgumentException("occupancy must be between 0 and 100");
        }
        if (sequence < 0) {
            throw new IllegalArgumentException("sequence must not be negative");
        }
    }

    public enum Status {
        NORMAL,
        WARNING,
        INCIDENT
    }
}
