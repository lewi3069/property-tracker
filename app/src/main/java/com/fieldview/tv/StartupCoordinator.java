package com.fieldview.tv;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.function.Consumer;

/** Application-thread admission queue, shared across viewer/Float handovers. */
final class StartupCoordinator {
    /**
     * A released Media3 attempt whose playback thread has not exited can still hold a decoder and an RTSP session.
     * Below this many such retirements only their own camera, and other hardware mains while a hardware main retires,
     * wait; at it, every new start waits until one exits.
     */
    static final int PLAYER_RETIREMENT_LIMIT = 2;
    private static final class Shared {
        static final StartupCoordinator VALUE=create();
        private static StartupCoordinator create() {
            android.os.Handler main=new android.os.Handler(android.os.Looper.getMainLooper());
            return new StartupCoordinator(new Scheduler() {
                public void post(Runnable task,long delay) { main.postDelayed(task,delay); }
                public void remove(Runnable task) { main.removeCallbacks(task); }
            },2,VideoProgress.TIMEOUT_MS);
        }
    }
    static StartupCoordinator shared() { return Shared.VALUE; }
    interface Scheduler {
        void post(Runnable task, long delayMs);
        void remove(Runnable task);
    }
    private final Scheduler scheduler;
    private final int limit;
    private final int retirementLimit;
    private final long deadlineMs;
    private final List<Ticket> waiting = new ArrayList<>();
    private final List<Retirement> players = new ArrayList<>();
    private final Runnable drain = this::drain;
    private int active;
    private int retiring;
    private long sequence;

    StartupCoordinator(Scheduler scheduler, int limit, long deadlineMs) {
        this(scheduler, limit, deadlineMs, PLAYER_RETIREMENT_LIMIT);
    }
    StartupCoordinator(Scheduler scheduler, int limit, long deadlineMs, int retirementLimit) {
        if (limit < 1 || deadlineMs < 1 || retirementLimit < 1) throw new IllegalArgumentException("Invalid startup budget");
        this.scheduler = scheduler; this.limit = limit; this.deadlineMs = deadlineMs; this.retirementLimit = retirementLimit;
    }
    /** The application-thread scheduler; Media3 retirement timers run on it too. */
    Scheduler scheduler() { return scheduler; }

    Ticket enqueue(boolean featured, Consumer<Ticket> start, Runnable abort) {
        return enqueue(null, false, featured, start, abort);
    }
    /** key is the stable camera identity; hardwareMain marks a start under the TV dense-center hardware-main policy. */
    Ticket enqueue(String key, boolean hardwareMain, boolean featured, Consumer<Ticket> start, Runnable abort) {
        Ticket ticket = new Ticket(key, hardwareMain, featured, sequence++, start, abort);
        waiting.add(ticket); pump(); return ticket;
    }
    private void pump() { scheduler.remove(drain); scheduler.post(drain, 0); }
    private void drain() {
        // Chosen afresh after every start: a start can finish, enqueue, release or retire synchronously.
        while (active < limit) {
            Ticket ticket = next();
            if (ticket == null) return;
            waiting.remove(ticket);
            ticket.admitted = true; active++;
            scheduler.post(ticket.deadline, deadlineMs);
            ticket.start.accept(ticket);
        }
    }
    /** The highest-priority waiting ticket that no pending retirement holds back. */
    private Ticket next() {
        if (retiring > 0 || players.size() >= retirementLimit) return null;
        waiting.sort(Comparator.<Ticket>comparingInt(t -> t.featured ? 0 : 1).thenComparingLong(t -> t.order));
        for (Ticket ticket : waiting) if (!ticket.done && !held(ticket)) return ticket;
        return null;
    }
    private boolean held(Ticket ticket) {
        for (Retirement player : players)
            if ((ticket.key != null && ticket.key.equals(player.key)) || (ticket.hardwareMain && player.hardwareMain)) return true;
        return false;
    }
    Runnable beginRelease() {
        retiring++;
        return new Runnable() {
            private boolean complete;
            @Override public void run() { if(complete)return;complete=true;retiring--;pump(); }
        };
    }
    /**
     * A released Media3 attempt whose owned playback thread may still be running. Its camera, and any other hardware
     * main if it was one, waits until complete(); other cameras start within the retirement limit.
     */
    Retirement beginPlayerRetirement(String key, boolean hardwareMain) {
        Retirement retirement = new Retirement(key, hardwareMain);
        players.add(retirement);
        return retirement;
    }

    final class Retirement {
        private final String key;
        private final boolean hardwareMain;
        private boolean complete;
        private Retirement(String key, boolean hardwareMain) { this.key = key; this.hardwareMain = hardwareMain; }
        /** Called once the playback thread has exited. Idempotent. */
        void complete() {
            if (complete) return;
            complete = true; players.remove(this); pump();
        }
    }

    final class Ticket {
        private boolean featured;
        private final String key;
        private final boolean hardwareMain;
        private final long order;
        private final Consumer<Ticket> start;
        private final Runnable abort;
        private final Runnable deadline;
        private boolean admitted, done;
        private Ticket(String key, boolean hardwareMain, boolean featured, long order, Consumer<Ticket> start, Runnable abort) {
            this.key = key; this.hardwareMain = hardwareMain;
            this.featured = featured; this.order = order; this.start = start; this.abort = abort;
            deadline = () -> {
                if (done) return;
                // Abort must detach/release the old player before the next admission.
                try { this.abort.run(); } finally { finish(); }
            };
        }
        /** Called after first frame, or after the cancelled/failed player has been released. */
        void finish() {
            if (done) return;
            done = true; waiting.remove(this); scheduler.remove(deadline);
            if (admitted) active--;
            pump();
        }
        void prioritize(boolean value) {
            if (done || admitted || featured == value) return;
            featured = value; pump();
        }
        void stopDeadline() { scheduler.remove(deadline); }
    }
}
