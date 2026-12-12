package lk.ac.uom.campuspulse.http;

import lk.ac.uom.campuspulse.core.Alert;
import lk.ac.uom.campuspulse.core.AlertSeverity;
import lk.ac.uom.campuspulse.core.MonitoringState;

import java.time.Instant;
import java.util.List;
import java.util.Objects;

/** Maps the shared live monitoring state to the HTTP module's response contracts. */
public final class CoreDataProviderAdapter implements MonitoringDataProvider {
    private final MonitoringState state;

    public CoreDataProviderAdapter(MonitoringState state) {
        this.state = Objects.requireNonNull(state, "state");
    }

    @Override
    public List<RoomSnapshot> getRooms() {
        return state.getRoomReadings().stream()
                .map(reading -> new RoomSnapshot(
                        reading.roomId(),
                        reading.temperature(),
                        null,
                        reading.warning() ? RoomSnapshot.Status.WARNING : RoomSnapshot.Status.NORMAL,
                        reading.lastUpdated(),
                        reading.sequence()
                ))
                .toList();
    }

    @Override
    public List<AlertEvent> getRecentAlerts(int limit) {
        return state.getAlerts(limit).stream()
                .map(CoreDataProviderAdapter::toAlertEvent)
                .toList();
    }

    @Override
    public HealthInfo getHealth() {
        return new HealthInfo(
                "UP",
                state.uptimeSeconds(),
                state.activeRoomCount(),
                state.alertCount(),
                Instant.now()
        );
    }

    private static AlertEvent toAlertEvent(Alert alert) {
        AlertEvent.Type type = alert.severity() == AlertSeverity.CRITICAL
                ? AlertEvent.Type.INCIDENT
                : AlertEvent.Type.WARNING;
        return new AlertEvent(alert.id(), type, alert.room(), alert.message(), alert.timestamp(), false);
    }
}
