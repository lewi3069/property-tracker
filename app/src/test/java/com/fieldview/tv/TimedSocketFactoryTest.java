package com.fieldview.tv;

import java.io.IOException;
import java.net.InetAddress;
import java.net.ServerSocket;
import java.net.Socket;
import java.net.SocketException;
import java.net.SocketTimeoutException;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import org.junit.Test;
import static org.junit.Assert.*;

public class TimedSocketFactoryTest {
    @Test public void connectedSocketPreservesNormalRtspConnections() throws Exception {
        try (ServerSocket server = new ServerSocket(0, 1, InetAddress.getLoopbackAddress());
             Socket client = new TimedSocketFactory(1000).createSocket(InetAddress.getLoopbackAddress(), server.getLocalPort());
             Socket accepted = server.accept()) {
            assertTrue(client.isConnected()); assertTrue(accepted.isConnected());
        }
    }
    @Test public void unconnectedSocketCanUseTheBoundedConnectOverload() throws Exception {
        try (ServerSocket server = new ServerSocket(0, 1, InetAddress.getLoopbackAddress());
             Socket client = new TimedSocketFactory(1000).createSocket()) {
            client.connect(server.getLocalSocketAddress(), 0);
            try (Socket accepted = server.accept()) { assertTrue(client.isConnected()); }
        }
    }
    @Test(timeout = 15_000) public void cancellationClosesOpenSocketsAndReleasesAPendingRead() throws Exception {
        TimedSocketFactory factory = new TimedSocketFactory(1000);
        try (ServerSocket server = new ServerSocket(0, 1, InetAddress.getLoopbackAddress());
             Socket client = factory.createSocket(InetAddress.getLoopbackAddress(), server.getLocalPort());
             Socket camera = server.accept()) {
            // The camera never answers, as when RTSP teardown waits on a silent peer.
            CountDownLatch reading = new CountDownLatch(1);
            Thread receiver = new Thread(() -> {
                reading.countDown();
                try { client.getInputStream().read(); } catch (IOException expected) { }
            });
            receiver.start();
            assertTrue(reading.await(5, TimeUnit.SECONDS));
            assertEquals(1, factory.cancel());
            receiver.join(5_000);
            assertFalse("Closing releases the blocked reader", receiver.isAlive());
            assertTrue(client.isClosed()); assertFalse(camera.isClosed());
            assertEquals("Cancellation is idempotent", 0, factory.cancel());
        }
    }
    @Test public void socketsRequestedAfterCancellationAreRefusedWithoutConnecting() throws Exception {
        TimedSocketFactory factory = new TimedSocketFactory(1000);
        try (ServerSocket server = new ServerSocket(0, 1, InetAddress.getLoopbackAddress())) {
            Socket early = factory.createSocket();
            assertEquals(1, factory.cancel()); assertTrue(early.isClosed());
            assertThrows("A socket cancelled before its connect cannot connect", SocketException.class,
                    () -> early.connect(server.getLocalSocketAddress()));
            assertThrows(IOException.class, () -> factory.createSocket());
            assertThrows(IOException.class, () -> factory.createSocket(InetAddress.getLoopbackAddress(), server.getLocalPort()));
            server.setSoTimeout(200);
            assertThrows("No connection was opened", SocketTimeoutException.class, server::accept);
        }
    }
    @Test public void closedSocketsStopBeingTracked() throws Exception {
        TimedSocketFactory factory = new TimedSocketFactory(1000);
        Socket closed = factory.createSocket(), open = factory.createSocket();
        closed.close();
        assertEquals(1, factory.cancel()); assertTrue(open.isClosed());
    }
    @Test(timeout = 30_000) public void concurrentCreationCannotOutliveCancellation() throws Exception {
        for (int round = 0; round < 20; round++) {
            TimedSocketFactory factory = new TimedSocketFactory(1000);
            List<Socket> created = Collections.synchronizedList(new ArrayList<>());
            AtomicInteger refused = new AtomicInteger();
            CountDownLatch go = new CountDownLatch(1);
            Thread[] creators = new Thread[4];
            for (int i = 0; i < creators.length; i++) {
                creators[i] = new Thread(() -> {
                    try { go.await(); } catch (InterruptedException interrupted) { return; }
                    for (int n = 0; n < 50; n++) {
                        try { created.add(factory.createSocket()); } catch (IOException expected) { refused.incrementAndGet(); }
                    }
                });
                creators[i].start();
            }
            go.countDown(); factory.cancel();
            for (Thread creator : creators) { creator.join(5_000); assertFalse(creator.isAlive()); }
            assertEquals(creators.length * 50, created.size() + refused.get());
            for (Socket socket : created) assertTrue("No socket escapes cancellation", socket.isClosed());
            assertEquals(0, factory.cancel());
        }
    }
}
