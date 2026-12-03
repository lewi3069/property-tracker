package com.fieldview.tv;

import java.io.IOException;
import java.net.InetAddress;
import java.net.InetSocketAddress;
import java.net.Socket;
import java.net.SocketAddress;
import java.net.SocketException;
import java.util.ArrayList;
import java.util.Collections;
import java.util.IdentityHashMap;
import java.util.List;
import java.util.Set;
import javax.net.SocketFactory;

/**
 * RTSP's RTP timeout does not cover the initial TCP handshake. One factory serves one playback attempt and tracks the
 * sockets it has created, so a stuck retirement can close them: closing unblocks a pending connect, read or write.
 */
public final class TimedSocketFactory extends SocketFactory {
    private final int timeoutMs;
    private final Object lock = new Object();
    private final Set<Socket> open = Collections.newSetFromMap(new IdentityHashMap<>());
    private boolean cancelled;

    public TimedSocketFactory(int timeoutMs) {
        if (timeoutMs < 1) throw new IllegalArgumentException("Connection timeout must be positive");
        this.timeoutMs = timeoutMs;
    }
    @Override public Socket createSocket() throws IOException {
        Socket socket = new AttemptSocket();
        synchronized (lock) {
            if (!cancelled) { open.add(socket); return socket; }
        }
        // Registration and cancellation share the lock: a socket is either closed by cancel() or never handed out.
        closeQuietly(socket);
        throw new SocketException("Playback attempt retired");
    }
    private Socket connected(InetSocketAddress remote, InetSocketAddress local) throws IOException {
        Socket socket = createSocket();
        try {
            if (local != null) socket.bind(local);
            socket.connect(remote);
            return socket;
        } catch (IOException | RuntimeException error) {
            closeQuietly(socket);
            throw error;
        }
    }
    @Override public Socket createSocket(String host, int port) throws IOException { return connected(new InetSocketAddress(host, port), null); }
    @Override public Socket createSocket(InetAddress host, int port) throws IOException { return connected(new InetSocketAddress(host, port), null); }
    @Override public Socket createSocket(String host, int port, InetAddress local, int localPort) throws IOException {
        return connected(new InetSocketAddress(host, port), new InetSocketAddress(local, localPort));
    }
    @Override public Socket createSocket(InetAddress host, int port, InetAddress local, int localPort) throws IOException {
        return connected(new InetSocketAddress(host, port), new InetSocketAddress(local, localPort));
    }

    /**
     * Closes every socket this attempt still has open and refuses new ones. Any thread; idempotent. Returns how many
     * were closed. Healthy RTSP teardown closes its own sockets first, so this acts only on a stuck retirement.
     */
    int cancel() {
        List<Socket> closing;
        synchronized (lock) {
            if (cancelled) return 0;
            cancelled = true; closing = new ArrayList<>(open); open.clear();
        }
        // Outside the lock: a socket's own close() also takes it to stop tracking itself.
        for (Socket socket : closing) closeQuietly(socket);
        return closing.size();
    }
    private void forget(Socket socket) { synchronized (lock) { open.remove(socket); } }
    private static void closeQuietly(Socket socket) {
        try { socket.close(); } catch (IOException ignored) { }
    }

    private final class AttemptSocket extends Socket {
        @Override public void connect(SocketAddress address) throws IOException { super.connect(address, timeoutMs); }
        @Override public void connect(SocketAddress address, int requestedTimeout) throws IOException {
            super.connect(address, requestedTimeout <= 0 ? timeoutMs : Math.min(requestedTimeout, timeoutMs));
        }
        @Override public void close() throws IOException {
            try { super.close(); } finally { forget(this); }
        }
    }
}
