package lk.ac.uom.campuspulse.tcp;

import java.util.concurrent.atomic.AtomicLong;

/**
 * Per-connection state for one connected staff client.
 * Each session is only touched by the one pool thread that serves that socket.
 */
public final class ClientSession {

    private static final AtomicLong NEXT_ID = new AtomicLong(0);

    private final long sessionNumber = NEXT_ID.incrementAndGet();
    private final String remoteAddress;
    private volatile String staffId;
    private final AtomicLong commandCount = new AtomicLong();

    public ClientSession(String remoteAddress) {
        this.remoteAddress = remoteAddress;
    }

    /** Name used for reports/acks: the HELLO staff ID, or "Staff Client #n (TCP)". */
    public String displayName() {
        String id = staffId;
        return id != null ? id : "Staff Client #" + sessionNumber + " (TCP)";
    }

    public long getSessionNumber() { return sessionNumber; }
    public String getRemoteAddress() { return remoteAddress; }
    public String getStaffId() { return staffId; }
    void setStaffId(String staffId) { this.staffId = staffId; }
    long incrementCommands() { return commandCount.incrementAndGet(); }
    public long getCommandCount() { return commandCount.get(); }
}
