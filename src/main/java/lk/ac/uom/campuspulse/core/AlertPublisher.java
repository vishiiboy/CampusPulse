package lk.ac.uom.campuspulse.core;

import java.io.IOException;

/**
 * Sends an already-stored alert to interested clients.
 * <p>
 * The multicast module supplies the implementation. Callers invoke
 * {@link #publish(Alert)} once per new alert id, after the alert is stored,
 * so subscribers and the dashboard describe the same event.
 */
public interface AlertPublisher extends AutoCloseable {

    /**
     * Announces one alert. The call does not store the alert and does not
     * retry if the datagram is lost.
     *
     * @param alert alert that has already been accepted into shared state
     * @throws IOException if the announcement cannot be sent
     */
    void publish(Alert alert) throws IOException;

    @Override
    void close();
}
