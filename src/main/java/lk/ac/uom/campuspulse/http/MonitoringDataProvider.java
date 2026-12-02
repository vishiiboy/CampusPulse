package lk.ac.uom.campuspulse.http;

import java.util.List;

/**
 * Boundary between the HTTP module and the campus monitoring state.
 */
public interface MonitoringDataProvider {
    List<RoomSnapshot> getRooms();

    List<AlertEvent> getRecentAlerts(int limit);

    HealthInfo getHealth();
}
