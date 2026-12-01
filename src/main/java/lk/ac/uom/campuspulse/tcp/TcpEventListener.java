package lk.ac.uom.campuspulse.tcp;

/**
 * Integration hook: other modules subscribe to things that happen over TCP.
 * <p>
 * Examples:
 * <ul>
 *   <li>Member 3 (Multicast): on {@link #onIncidentReported}, publish an emergency alert to the group.</li>
 *   <li>Member 2 / core rules: on {@link #onThresholdChanged}, apply the new warning threshold.</li>
 *   <li>Member 5 (HTTP): read incidents from the {@link IncidentRegistry} for {@code /api/alerts}.</li>
 * </ul>
 * Callbacks run on the TCP client's pool thread, so keep them quick and thread-safe.
 * All methods have empty defaults, so you implement only the ones you need.
 */
public interface TcpEventListener {

    default void onIncidentReported(Incident incident) {
    }

    default void onIncidentAcknowledged(Incident incident) {
    }

    default void onIncidentResolved(Incident incident) {
    }

    default void onThresholdChanged(String metric, double value) {
    }
}
