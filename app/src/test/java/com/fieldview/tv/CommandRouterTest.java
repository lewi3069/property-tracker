package com.fieldview.tv;

import org.junit.Test;
import org.json.JSONObject;
import java.util.Arrays;
import java.util.Collections;
import static org.junit.Assert.*;

public class CommandRouterTest {
    private ViewSelector selector() {
        return new ViewSelector(Arrays.asList("barn", "yard"), Collections.singletonMap("yard", Collections.singletonList("yard")), 2);
    }
    private String activity(String event, long expires) throws Exception {
        return new JSONObject().put("type", "activity").put("camera_id", "barn").put("event_id", event).put("expires_at", expires).toString();
    }
    @Test public void retainedDuplicateAndExpiredActivityAreRejected() throws Exception {
        CommandRouter router = new CommandRouter(selector(), (count, until) -> fail());
        assertFalse(router.accept(activity("a", 30_000), true, 0));
        assertTrue(router.accept(activity("a", 30_000), false, 0));
        assertFalse(router.accept(activity("a", 30_000), false, 1));
        assertFalse(router.accept(activity("b", 30_000), false, 30_000));
        assertFalse(router.accept(activity("c", 999_999), false, 0));
    }
    @Test public void malformedOrOversizedMessagesCannotChangeTheView() {
        CommandRouter router = new CommandRouter(selector(), (count, until) -> fail());
        assertFalse(router.accept("not JSON", false, 0));
        assertFalse(router.accept("{\"type\":\"activity\"}", false, 0));
        assertFalse(router.accept(new String(new char[8193]), false, 0));
    }
    @Test public void motionOffClearsActivityWithoutWaitingForExpiry() throws Exception {
        ViewSelector selector = selector(); CommandRouter router = new CommandRouter(selector, (count, until) -> fail());
        assertTrue(router.accept(activity("on", 30000), false, 0));
        assertEquals("activity", selector.snapshot(0).reason);
        String off = new JSONObject().put("type", "activity_end").put("camera_id", "barn").put("event_id", "off").put("expires_at", 31000).toString();
        assertTrue(router.accept(off, false, 1000)); assertEquals("overview", selector.snapshot(1000).reason);
        assertFalse(router.accept(off, false, 1001));
    }

    @Test public void adaptiveLayoutMeasuresQuietTimeFromMotionOffReceiptNotItsEnvelopeExpiry() throws Exception {
        java.util.List<String> ids = new java.util.ArrayList<>(); ids.add("barn");
        for (int i = 0; i < 12; i++) ids.add("camera-" + i);
        ViewSelector selector = new ViewSelector(ids, Collections.emptyMap(), 13, 13); selector.setMotionLayoutEight(true);
        CommandRouter router = new CommandRouter(selector, (count, until) -> fail());
        assertTrue(router.accept(activity("on", 30000), false, 0)); selector.snapshot(0);
        String off = new JSONObject().put("type", "activity_end").put("camera_id", "barn").put("event_id", "off").put("expires_at", 31000).toString();
        assertTrue(router.accept(off, false, 1000)); assertEquals(8, selector.snapshot(15999).visible.size());
        assertTrue(router.accept(off.replace("\"off\"", "\"repeat-off\""), false, 15999));
        assertEquals(13, selector.snapshot(16000).visible.size());
    }

    @Test public void floatingControlsRejectRetainedExpiredUnknownAndDuplicateRequests() {
        int[] applied = {0};
        CommandRouter router = new CommandRouter((id, active, now, until, animal, prefer) -> "barn".equals(id), (action, id) -> { if ("select".equals(action) && !"barn".equals(id)) return false; applied[0]++; return true; });
        String select = "{\"type\":\"floating\",\"action\":\"select\",\"camera_id\":\"barn\",\"event_id\":\"one\",\"expires_at\":30000}";
        assertFalse(router.accept(select, true, 0)); assertTrue(router.accept(select, false, 0));
        assertFalse(router.accept(select, false, 1)); assertEquals(1, applied[0]);
        assertFalse(router.accept(select.replace("barn", "disabled").replace("one", "two"), false, 1));
        assertFalse(router.accept(select.replace("one", "old"), false, 30000));
        assertFalse(router.accept(select.replace("select", "open"), false, 1));
        assertTrue(router.accept("{\"type\":\"floating\",\"action\":\"close\",\"event_id\":\"close\",\"expires_at\":30000}", false, 1));
        assertEquals(2, applied[0]);
        assertFalse(new CommandRouter(selector(), (count, until) -> fail()).accept(select, false, 0));
    }
    @Test public void temporaryLayoutAcceptsIsoExpiryAndOnlyIntegralCounts() {
        int[] applied = {0};
        CommandRouter router = new CommandRouter(selector(), (count, until) -> applied[0] = count);
        assertTrue(router.accept("{\"type\":\"layout\",\"max_visible\":6,\"expires_at\":\"2026-11-02T15:30:30Z\"}", false, 1_793_633_400_000L));
        assertEquals(6, applied[0]);
        assertFalse(router.accept("{\"type\":\"layout\",\"max_visible\":1.5,\"expires_at\":30000}", false, 0));
        assertFalse(router.accept("{\"type\":\"layout\",\"max_visible\":\"9\",\"expires_at\":30000}", false, 0));
        assertFalse(router.accept("{\"type\":\"layout\",\"max_visible\":16,\"expires_at\":30000}", false, 0));
    }
    @Test public void oldOrOutOfOrderHorseReportsAreRejectedIncludingAfterSignalLoss() throws Exception {
        ViewSelector selector = selector();
        CommandRouter router = new CommandRouter(selector, (count, until) -> fail());
        JSONObject location = new JSONObject().put("type", "location").put("horse_id", "horse-1").put("zone", "yard").put("observed_at", 1000);
        assertTrue(router.accept(location.toString(), false, 1000));
        assertFalse(router.accept(location.toString(), false, 1001));
        location.put("observed_at", 2000).put("zone", "unknown");
        assertTrue(router.accept(location.toString(), false, 2000));
        location.put("observed_at", 1500).put("zone", "yard");
        assertFalse(router.accept(location.toString(), false, 2001));
        assertTrue(selector.snapshot(10_000).featured.isEmpty());
        location.put("observed_at", Long.MIN_VALUE);
        assertFalse(router.accept(location.toString(), false, 100_000));
    }

    private String flagged(String camera, String event, long expires, Object animal, Object prefer) throws Exception {
        JSONObject message = new JSONObject().put("type", "activity").put("camera_id", camera).put("event_id", event).put("expires_at", expires);
        if (animal != null) message.put("animal", animal);
        if (prefer != null) message.put("prefer_animals", prefer);
        return message.toString();
    }
    @Test public void animalFlagsMustBeJsonBooleansAndRejectedMessagesDoNotConsumeTheirEventId() throws Exception {
        ViewSelector selector = selector(); CommandRouter router = new CommandRouter(selector, (count, until) -> fail());
        for (Object bad : new Object[]{"true", 1, JSONObject.NULL}) {
            assertFalse(router.accept(flagged("barn", "event", 30_000, bad, null), false, 0));
            assertFalse(router.accept(flagged("barn", "event", 30_000, true, bad), false, 0));
        }
        String end = new JSONObject().put("type", "activity_end").put("camera_id", "barn").put("event_id", "end")
                .put("expires_at", 30_000).put("animal", "false").toString();
        assertFalse(router.accept(end, false, 0));
        assertEquals("overview", selector.snapshot(0).reason);
        assertTrue(router.accept(flagged("barn", "event", 30_000, true, true), false, 0));
        assertEquals(Collections.singletonList("barn"), selector.snapshot(0).featured);
        assertFalse(router.accept(flagged("barn", "event", 30_000, true, true), false, 1));
        // "active":false still clears, whatever the animal flag says.
        String off = new JSONObject(flagged("barn", "off", 30_000, true, true)).put("active", false).toString();
        assertTrue(router.accept(off, false, 2)); assertEquals("overview", selector.snapshot(2).reason);
    }
    @Test public void homeAssistantOptInLetsAnAnimalOutrankEarlierOrdinaryActivityUntilItClears() throws Exception {
        ViewSelector selector = new ViewSelector(Arrays.asList("barn", "yard"), Collections.emptyMap(), 1);
        CommandRouter router = new CommandRouter(selector, (count, until) -> fail());
        assertTrue(router.accept(flagged("yard", "yard-on", 60_000, null, null), false, 0));
        assertEquals(Collections.singletonList("yard"), selector.snapshot(0).featured);
        // Without any opt-in the flag is ordinary activity: older APK behaviour and the equal-priority dwell apply.
        assertTrue(router.accept(flagged("barn", "barn-on", 30_000, true, false), false, 1_000));
        assertEquals(Collections.singletonList("yard"), selector.snapshot(1_000).featured);
        assertTrue(router.accept(flagged("barn", "barn-refresh", 31_000, true, true), false, 2_000));
        assertEquals(Collections.singletonList("barn"), selector.snapshot(2_000).featured);
        assertTrue(router.accept(flagged("yard", "yard-refresh", 60_000, null, null), false, 20_000));
        assertEquals(Collections.singletonList("barn"), selector.snapshot(20_000).featured);
        String end = new JSONObject().put("type", "activity_end").put("camera_id", "barn").put("event_id", "barn-off").put("expires_at", 40_000).toString();
        assertTrue(router.accept(end, false, 21_000));
        assertEquals(Collections.singletonList("yard"), selector.snapshot(21_000).featured);
    }

    @Test public void remoteLayoutCannotBypassDevicePlaybackLimit() {
        ViewSelector selector = new ViewSelector(Arrays.asList("a", "b", "c", "d", "e", "f", "g", "h", "i"), Collections.emptyMap(), 2, 4);
        CommandRouter router = new CommandRouter(selector, (count, until) -> selector.setCapacity(count));
        assertTrue(router.accept("{\"type\":\"layout\",\"max_visible\":9,\"expires_at\":30000}", false, 0));
        assertEquals(4, selector.snapshot(1).visible.size());
    }
}
