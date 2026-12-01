package lk.ac.uom.campuspulse.multicast;

/**
 * A datagram is not a valid CampusPulse alert announcement.
 * Receivers report it and keep listening.
 */
public class MalformedAlertException extends IllegalArgumentException {

    public MalformedAlertException(String message) {
        super(message);
    }
}
