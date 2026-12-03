package lk.ac.uom.campuspulse.http;

import java.time.Instant;
import java.util.Objects;

public record HealthInfo(
        String status,
        long uptimeSeconds,
        int activeRooms,
        int alertCount,
        Instant timestamp
) {
    public HealthInfo {
        status = Objects.requireNonNull(status, "status");
        timestamp = Objects.requireNonNull(timestamp, "timestamp");
        if (status.isBlank()) {
            throw new IllegalArgumentException("status must not be blank");
        }
        if (uptimeSeconds < 0 || activeRooms < 0 || alertCount < 0) {
            throw new IllegalArgumentException("health counts must not be negative");
        }
    }
}
