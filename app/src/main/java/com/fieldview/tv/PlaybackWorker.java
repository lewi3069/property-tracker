package com.fieldview.tv;

import android.os.Handler;
import android.os.HandlerThread;
import android.os.Looper;
import android.os.Process;
import java.util.function.Consumer;

/**
 * The Media3 playback thread of one attempt, owned here and given to ExoPlayer through setPlaybackLooper, together
 * with the attempt's sockets.
 *
 * <p>ExoPlayer.release() waits a bounded time and can return while this thread is still releasing the decoder and
 * the RTSP session. Retirement therefore queues the looper shutdown behind that release, closes the attempt's sockets
 * if teardown has not finished in time, and completes only once the thread has actually exited. Apart from the
 * thread's own loop, everything runs on the application thread; no thread is created to watch a retirement.
 */
final class PlaybackWorker {
    static final String THREAD_NAME = "Media3-Playback";
    /** Healthy RTSP teardown (TEARDOWN, then socket close) normally finishes well within this after release(). */
    static final long SOCKET_CANCEL_MS = 2_000;
    /** Exit checks back off from the first interval to the last; socket cancellation restarts them. */
    static final long FIRST_CHECK_MS = 20, MAX_CHECK_MS = 5_000;

    private final HandlerThread thread;
    private final Handler handler;
    private final TimedSocketFactory sockets;
    private final Runnable check = this::checkExit, cancel = this::cancelSockets;
    private StartupCoordinator.Scheduler main;
    private Runnable exited;
    private Consumer<String> log;
    private boolean retiring, socketsCancelled, reportedStuck, done;
    private long interval, checkAtMs;

    private PlaybackWorker(HandlerThread thread, Looper looper, TimedSocketFactory sockets) {
        this.thread = thread; this.handler = new Handler(looper); this.sockets = sockets;
    }

    /** Starts the attempt's playback thread; null when the platform cannot start another thread. */
    static PlaybackWorker start(TimedSocketFactory sockets) {
        // Media3's own playback thread uses the same priority.
        return start(new HandlerThread(THREAD_NAME, Process.THREAD_PRIORITY_AUDIO), sockets);
    }
    static PlaybackWorker start(HandlerThread thread, TimedSocketFactory sockets) {
        try {
            thread.start();
        } catch (OutOfMemoryError notStarted) {
            // Thread.start reports thread or stack exhaustion this way. Only this call is covered and the thread never
            // ran, so nothing is left to release; any other OutOfMemoryError propagates.
            return null;
        }
        // Waits for the new looper, as ExoPlayer itself does when it creates its playback thread.
        Looper looper = thread.getLooper();
        return looper == null ? null : new PlaybackWorker(thread, looper, sockets);
    }

    Looper looper() { return handler.getLooper(); }
    TimedSocketFactory sockets() { return sockets; }

    /**
     * Once, on the application thread, after ExoPlayer.release() has returned or when no player was built. exited
     * runs once, on that thread, after the playback thread has ended. log receives fixed codes only.
     */
    void retire(StartupCoordinator.Scheduler main, Runnable exited, Consumer<String> log) {
        if (retiring) return;
        retiring = true; this.main = main; this.exited = exited; this.log = log;
        // A queued quitSafely, never quit() from here: Media3's queued release, and anything else already due, runs first.
        handler.post(thread::quitSafely);
        main.post(cancel, SOCKET_CANCEL_MS);
        interval = FIRST_CHECK_MS; scheduleCheck(0);
    }
    private void scheduleCheck(long fromMs) {
        checkAtMs = fromMs + interval;
        main.remove(check); main.post(check, interval);
    }
    private void checkExit() {
        if (done) return;
        if (!thread.isAlive()) { finish(); return; }
        long now = checkAtMs;
        interval = Math.min(MAX_CHECK_MS, interval * 2);
        if (socketsCancelled && !reportedStuck && interval == MAX_CHECK_MS) {
            reportedStuck = true;
            log.accept("event=media3_retire code=WORKER_STUCK waited_ms=" + now);
        }
        scheduleCheck(now);
    }
    private void cancelSockets() {
        if (done || socketsCancelled) return;
        socketsCancelled = true;
        int closed = sockets.cancel();
        log.accept("event=media3_retire code=SOCKETS_CANCELLED sockets=" + closed + " waited_ms=" + SOCKET_CANCEL_MS);
        // Closing usually lets the teardown finish at once, so look again promptly.
        interval = FIRST_CHECK_MS; scheduleCheck(SOCKET_CANCEL_MS);
    }
    private void finish() {
        done = true; main.remove(check); main.remove(cancel);
        // Healthy Media3 release closes its sockets. Close any it left open before admitting a replacement.
        sockets.cancel();
        if (socketsCancelled) log.accept("event=media3_retire code=WORKER_EXITED waited_ms=" + checkAtMs);
        Runnable complete = exited; exited = null; log = null;
        complete.run();
    }
}
