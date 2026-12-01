package io.github.mbanucu.wirelessadbkeeper;

/**
 * One way to ask adbd to listen on the fixed TCP port, i.e. to send
 * {@code tcpip:5555}. {@link PinnedPort} owns when to ask; a transport owns how.
 *
 * <p>The in-app implementation ({@code TlsPinTransport}, Gradle build only)
 * uses the app's own paired key over TLS. There is no Termux fallback: the
 * dependency-free build has no transport and reports that it cannot pin.
 *
 * <p>{@code tcpip} tears down the transport that sent it; the in-app
 * implementation closes its connection and lets the next port probe confirm
 * the new listener. This seam carries only the request and its success or
 * refusal.
 */
public interface PinTransport {
    /** Short name for the verbose log and diagnostics. */
    String name();

    /**
     * Sends {@code tcpip:<port>}.
     *
     * @return true when the request left the app, false when it was refused
     */
    boolean request(int port);
}
