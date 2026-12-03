package com.fieldview.tv;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import org.junit.Test;
import static org.junit.Assert.*;

public class StartupCoordinatorTest {
    @Test public void nativeRetirementBlocksNewStartsUntilAllReleasesComplete() {
        Clock clock=new Clock();StartupCoordinator c=new StartupCoordinator(clock,2,20000);
        Runnable first=c.beginRelease(),second=c.beginRelease();List<String> starts=new ArrayList<>();
        c.enqueue(true,t->starts.add("new"),()->{});clock.advance(25000);assertTrue(starts.isEmpty());
        first.run();first.run();clock.advance(0);assertTrue(starts.isEmpty());
        second.run();clock.advance(0);assertEquals(List.of("new"),starts);
    }
    private static final class Clock implements StartupCoordinator.Scheduler {
        private static final class Task {
            Runnable run; long at, sequence;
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
    @Test public void twoStartsAtATimeWithFeaturedPriorityAndFifoWithinPriority() {
        Clock clock = new Clock(); StartupCoordinator c = new StartupCoordinator(clock, 2, 20_000);
        List<String> starts = new ArrayList<>();
        c.enqueue(false, t -> starts.add("grid1"), () -> fail("early timeout"));
        c.enqueue(false, t -> starts.add("grid2"), () -> fail("early timeout"));
        StartupCoordinator.Ticket feature = c.enqueue(true, t -> starts.add("feature"), () -> fail("early timeout"));
        assertTrue(starts.isEmpty()); clock.advance(0);
        assertEquals(List.of("feature", "grid1"), starts);
        feature.finish(); clock.advance(0);
        assertEquals(List.of("feature", "grid1", "grid2"), starts);
    }
    @Test public void timeoutReleasesAttemptBeforeAdmittingNextAndLateCompletionDoesNotFreeItsSlot() {
        Clock clock = new Clock(); StartupCoordinator c = new StartupCoordinator(clock, 1, 20_000);
        List<String> events = new ArrayList<>();
        StartupCoordinator.Ticket old = c.enqueue(false, t -> events.add("old-start"), () -> events.add("old-release"));
        StartupCoordinator.Ticket next = c.enqueue(false, t -> events.add("next-start"), () -> events.add("next-release"));
        c.enqueue(false, t -> events.add("third-start"), () -> {});
        clock.advance(20_000);
        assertEquals(List.of("old-start", "old-release", "next-start"), events);
        old.finish(); clock.advance(0);
        assertEquals(3, events.size());
        next.finish(); clock.advance(0); assertEquals("third-start", events.get(3));
    }
    @Test public void queuedWorkHasNoDeadlineUntilAdmittedAndCancelledWorkNeverStarts() {
        Clock clock = new Clock(); StartupCoordinator c = new StartupCoordinator(clock, 1, 20_000);
        StartupCoordinator.Ticket first = c.enqueue(false, t -> {}, () -> fail("first finished"));
        List<Long> starts = new ArrayList<>();
        c.enqueue(false, t -> starts.add(clock.now), () -> starts.add(-clock.now));
        StartupCoordinator.Ticket cancelled = c.enqueue(true, t -> fail("cancelled"), () -> fail("cancelled timeout"));
        cancelled.finish(); clock.advance(15_000); first.finish(); clock.advance(0);
        assertEquals(List.of(15_000L), starts);
        clock.advance(19_999); assertEquals(1, starts.size());
        clock.advance(1); assertEquals(List.of(15_000L, -35_000L), starts);
    }
    @Test public void aRetiringMedia3PlayerHoldsOnlyItsOwnCameraWhileOtherCamerasStart() {
        Clock clock = new Clock(); StartupCoordinator c = new StartupCoordinator(clock, 2, 20_000);
        StartupCoordinator.Retirement old = c.beginPlayerRetirement("camera:a", false);
        List<String> events = new ArrayList<>();
        c.enqueue("camera:a", false, true, t -> events.add("a-start"), () -> events.add("a-timeout"));
        c.enqueue("camera:b", false, false, t -> events.add("b-start"), () -> {});
        clock.advance(25_000);
        // Featured priority does not bypass the camera's own retirement, and a held start has no deadline running.
        assertEquals(List.of("b-start"), events);
        old.complete(); old.complete(); clock.advance(0);
        assertEquals(List.of("b-start", "a-start"), events);
    }
    @Test public void aRetiringHardwareMainHoldsEveryHardwareMainButNotOrdinaryStarts() {
        Clock clock = new Clock(); StartupCoordinator c = new StartupCoordinator(clock, 2, 20_000);
        StartupCoordinator.Retirement center = c.beginPlayerRetirement("camera:a", true);
        List<String> events = new ArrayList<>();
        c.enqueue("camera:b", true, true, t -> events.add("b-center"), () -> {});
        StartupCoordinator.Ticket grid = c.enqueue("camera:c", false, false, t -> events.add("c-grid"), () -> {});
        c.enqueue("camera:a", false, false, t -> events.add("a-fallback"), () -> {});
        clock.advance(0);
        assertEquals("Only one hardware main at a time, across a camera change", List.of("c-grid"), events);
        center.complete(); clock.advance(0);
        assertEquals(List.of("c-grid", "b-center"), events);
        grid.finish(); clock.advance(0);
        assertEquals(List.of("c-grid", "b-center", "a-fallback"), events);
    }
    @Test public void anOrdinaryRetirementDoesNotHoldAnotherCamerasHardwareMain() {
        Clock clock = new Clock(); StartupCoordinator c = new StartupCoordinator(clock, 2, 20_000);
        c.beginPlayerRetirement("camera:a", false);
        List<String> events = new ArrayList<>();
        c.enqueue("camera:b", true, true, t -> events.add("b-center"), () -> {});
        clock.advance(0); assertEquals(List.of("b-center"), events);
    }
    @Test public void stuckRetirementsAreBoundedAndOneNeverBlocksUnrelatedStarts() {
        Clock clock = new Clock(); StartupCoordinator c = new StartupCoordinator(clock, 2, 20_000, 2);
        StartupCoordinator.Retirement first = c.beginPlayerRetirement("camera:a", false);
        List<String> events = new ArrayList<>();
        c.enqueue("camera:b", false, false, t -> events.add("b"), () -> {});
        clock.advance(0); assertEquals(List.of("b"), events);
        c.beginPlayerRetirement("camera:c", false);
        c.enqueue("camera:d", false, false, t -> events.add("d"), () -> {});
        clock.advance(60_000);
        assertEquals("At the bound every new start waits, with free admission slots", List.of("b"), events);
        first.complete(); clock.advance(0);
        assertEquals(List.of("b", "d"), events);
    }
    @Test public void aCancelledStartWaitingOnARetirementNeverStartsLater() {
        Clock clock = new Clock(); StartupCoordinator c = new StartupCoordinator(clock, 2, 20_000);
        StartupCoordinator.Retirement old = c.beginPlayerRetirement("camera:a", false);
        StartupCoordinator.Ticket waiting = c.enqueue("camera:a", false, false, t -> fail("cancelled start"), () -> fail("cancelled timeout"));
        clock.advance(1_000); waiting.finish(); waiting.finish();
        old.complete(); clock.advance(60_000);
        List<String> starts = new ArrayList<>();
        c.enqueue("camera:a", false, false, t -> starts.add("fresh"), () -> {});
        clock.advance(0); assertEquals(List.of("fresh"), starts);
    }
    @Test public void aStartThatRetiresAnotherCameraHoldsItInTheSameAdmissionPass() {
        Clock clock = new Clock(); StartupCoordinator c = new StartupCoordinator(clock, 2, 20_000);
        List<String> events = new ArrayList<>(); List<StartupCoordinator.Retirement> retired = new ArrayList<>();
        c.enqueue("camera:a", false, true, t -> { events.add("a"); retired.add(c.beginPlayerRetirement("camera:b", false)); }, () -> {});
        c.enqueue("camera:b", false, false, t -> events.add("b"), () -> {});
        clock.advance(0); assertEquals(List.of("a"), events);
        retired.get(0).complete(); clock.advance(0); assertEquals(List.of("a", "b"), events);
    }
    @Test public void nativeDisposalStillBlocksEveryStartAlongsideMedia3Retirements() {
        Clock clock = new Clock(); StartupCoordinator c = new StartupCoordinator(clock, 2, 20_000);
        Runnable nativeDone = c.beginRelease();
        StartupCoordinator.Retirement media3 = c.beginPlayerRetirement("camera:a", false);
        List<String> starts = new ArrayList<>();
        c.enqueue("camera:b", false, false, t -> starts.add("b"), () -> {});
        c.enqueue(false, t -> starts.add("unkeyed"), () -> {});
        clock.advance(25_000); assertTrue(starts.isEmpty());
        media3.complete(); clock.advance(0); assertTrue("The native barrier is still global", starts.isEmpty());
        nativeDone.run(); clock.advance(0); assertEquals(List.of("b", "unkeyed"), starts);
    }
}
