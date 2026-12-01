/**
 * Group emergency announcements for CampusPulse (Member 3, IP multicast).
 * <p>
 * {@link lk.ac.uom.campuspulse.multicast.MulticastAlertPublisher} sends one
 * datagram per alert to {@code 230.0.0.1:4446}. Each
 * {@link lk.ac.uom.campuspulse.multicast.MulticastAlertReceiver} joins that
 * group, prints the same datagram, and can leave. Receiver loops block in
 * {@code receive} and stay off the shared thread pool. {@code publish} is the
 * short call a pool worker may run.
 */
package lk.ac.uom.campuspulse.multicast;
