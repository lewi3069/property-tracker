package com.fieldview.tv;

import android.os.Handler;
import android.os.HandlerThread;
import java.io.IOException;
import java.lang.reflect.Field;
import java.net.InetAddress;
import java.net.ServerSocket;
import java.net.Socket;
import java.util.ArrayList;
import java.util.Collections;
import java.util.Comparator;
import java.util.List;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import org.junit.Test;
import org.junit.runner.RunWith;
import org.robolectric.RobolectricTestRunner;
import org.robolectric.annotation.Config;
import static org.junit.Assert.*;

/** Real playback threads; retirement timers run only when the test advances its application-thread clock. */
@RunWith(RobolectricTestRunner.class)
@Config(sdk = 28)
public class PlaybackWorkerTest {
    private static final class Clock implements StartupCoordinator.Scheduler {
        private static final class Task {
            final Runnable run; final long at, sequence;
            Task(Runnable run, long at, long sequence) { this.run = run; this.at = at; this.sequence = sequence; }
        }
        long now, sequence;
        final List<Task> tasks = new ArrayList<>();
        public void post(Runnable run, long delay) { tasks.add(new Task(run, now + delay, sequence++)); }
        public void remove(Runnable run) { tasks.removeIf(t -> t.run == run); }
        void advance(long duration) {
            long end = now + duration;
            while (true) {
                tasks.sort(Comparator.<Task>comparingLong(t -> t.at).thenComparingLong(t -> t.sequence));
                if (tasks.isEmpty() || tasks.get(0).at > end) break;
                Task task = tasks.remove(0); now = task.at; task.run.run();
            }
            now = end;
        }
    }
    private static Thread thread(PlaybackWorker worker) throws Exception {
        Field field = PlaybackWorker.class.getDeclaredField("thread"); field.setAccessible(true);
        return (Thread) field.get(worker);
    }
    /** Waits on the test thread only; production never joins the playback thread. */
    private static void awaitExit(PlaybackWorker worker) throws Exception {
        Thread thread = thread(worker); thread.join(5_000);
        assertFalse("The playback thread exits", thread.isAlive());
    }
    private static void hold(CountDownLatch latch) {
        try { latch.await(30, TimeUnit.SECONDS); } catch (InterruptedException interrupted) { Thread.currentThread().interrupt(); }
    }

    @Test public void retirementRunsQueuedTeardownFirstAndClosesAnySocketItLeftBehind() throws Exception {
        PlaybackWorker worker = PlaybackWorker.start(new TimedSocketFactory(1_000));
        assertNotNull(worker); assertEquals(PlaybackWorker.THREAD_NAME, thread(worker).getName());
        Socket rtsp = worker.sockets().createSocket();
        CountDownLatch teardown = new CountDownLatch(1);
        List<String> order = Collections.synchronizedList(new ArrayList<>());
        try {
            // Stands in for Media3's release message, still running after release() stopped waiting for it.
            new Handler(worker.looper()).post(() -> { hold(teardown); order.add("teardown"); });
            Clock clock = new Clock(); int[] exited = {0}; List<String> logs = new ArrayList<>();
            worker.retire(clock, () -> exited[0]++, logs::add);
            clock.advance(1_000);
            assertEquals(0, exited[0]); assertTrue("The queued teardown is not discarded", thread(worker).isAlive());
            teardown.countDown(); awaitExit(worker);
            assertEquals(List.of("teardown"), order);
            assertFalse("The grace-period cancellation has not run", rtsp.isClosed());
            clock.advance(500);
            assertEquals("Completes on the next check after the thread exits", 1, exited[0]);
            clock.advance(60_000);
            assertEquals(1, exited[0]);
            assertTrue("A leftover socket is closed before replacement admission", rtsp.isClosed());
            assertTrue(logs.toString(), logs.isEmpty());
        } finally { teardown.countDown(); rtsp.close(); }
    }

    @Test public void stuckTeardownHasItsSocketsCancelledAndCompletesOnlyAfterTheThreadExits() throws Exception {
        PlaybackWorker worker = PlaybackWorker.start(new TimedSocketFactory(1_000));
        try (ServerSocket server = new ServerSocket(0, 1, InetAddress.getLoopbackAddress());
             Socket rtsp = worker.sockets().createSocket(InetAddress.getLoopbackAddress(), server.getLocalPort());
             Socket camera = server.accept()) {
            CountDownLatch reading = new CountDownLatch(1);
            // The playback thread blocks on a silent camera, as RTSP teardown can.
            new Handler(worker.looper()).post(() -> {
                reading.countDown();
                try { rtsp.getInputStream().read(); } catch (IOException expected) { }
            });
            assertTrue(reading.await(5, TimeUnit.SECONDS));
            Clock clock = new Clock(); int[] exited = {0}; List<String> logs = new ArrayList<>();
            worker.retire(clock, () -> exited[0]++, logs::add);
            clock.advance(PlaybackWorker.SOCKET_CANCEL_MS - 1);
            assertFalse("Healthy teardown gets its grace period", rtsp.isClosed());
            assertEquals(0, exited[0]); assertTrue(logs.isEmpty());
            clock.advance(1);
            assertTrue(rtsp.isClosed());
            assertEquals(List.of("event=media3_retire code=SOCKETS_CANCELLED sockets=1 waited_ms=2000"), logs);
            assertEquals("Cancellation alone does not complete the retirement", 0, exited[0]);
            awaitExit(worker);
            clock.advance(PlaybackWorker.FIRST_CHECK_MS);
            assertEquals(1, exited[0]);
            assertEquals("event=media3_retire code=WORKER_EXITED waited_ms=2020", logs.get(1));
            clock.advance(60_000);
            assertEquals(1, exited[0]); assertEquals(2, logs.size());
        }
    }

    @Test public void aWorkerThatStaysStuckIsReportedOnceAndCompletesWhenItFinallyExits() throws Exception {
        PlaybackWorker worker = PlaybackWorker.start(new TimedSocketFactory(1_000));
        CountDownLatch decoder = new CountDownLatch(1);
        try {
            // Blocked outside any socket, as in a slow codec release: cancellation cannot free it.
            new Handler(worker.looper()).post(() -> hold(decoder));
            Clock clock = new Clock(); int[] exited = {0}; List<String> logs = new ArrayList<>();
            worker.retire(clock, () -> exited[0]++, logs::add);
            clock.advance(60_000);
            assertEquals(0, exited[0]); assertEquals(logs.toString(), 2, logs.size());
            assertEquals("event=media3_retire code=SOCKETS_CANCELLED sockets=0 waited_ms=2000", logs.get(0));
            assertTrue(logs.get(1), logs.get(1).startsWith("event=media3_retire code=WORKER_STUCK waited_ms="));
            decoder.countDown(); awaitExit(worker);
            clock.advance(PlaybackWorker.MAX_CHECK_MS);
            assertEquals(1, exited[0]); assertEquals(3, logs.size());
            assertTrue(logs.get(2), logs.get(2).startsWith("event=media3_retire code=WORKER_EXITED waited_ms="));
        } finally { decoder.countDown(); }
    }

    @Test public void aWorkerRetiredBeforeAnyPlayerExitsAndRetiresOnlyOnce() throws Exception {
        PlaybackWorker worker = PlaybackWorker.start(new TimedSocketFactory(1_000));
        Clock clock = new Clock(); int[] exited = {0}; List<String> logs = new ArrayList<>();
        worker.retire(clock, () -> exited[0]++, logs::add);
        worker.retire(clock, () -> exited[0]++, logs::add);
        awaitExit(worker);
        clock.advance(PlaybackWorker.FIRST_CHECK_MS);
        assertEquals(1, exited[0]);
        clock.advance(60_000);
        assertEquals(1, exited[0]); assertTrue(logs.isEmpty());
    }

    @Test public void threadExhaustionAtWorkerStartIsReportedAsUnavailable() {
        HandlerThread exhausted = new HandlerThread("exhausted") {
            @Override public synchronized void start() {
                throw new OutOfMemoryError("pthread_create (1040KB stack) failed: Try again");
            }
        };
        assertNull(PlaybackWorker.start(exhausted, new TimedSocketFactory(1_000)));
        assertFalse(exhausted.isAlive());
    }
}
