package com.fieldview.tv;

import android.app.Activity;
import android.os.Looper;
import android.os.SystemClock;
import android.widget.TextView;
import androidx.media3.common.Player;
import androidx.media3.common.MimeTypes;
import androidx.media3.common.C;
import androidx.media3.common.Format;
import androidx.media3.common.TrackGroup;
import androidx.media3.common.Tracks;
import androidx.media3.exoplayer.trackselection.DefaultTrackSelector;
import androidx.media3.exoplayer.ExoPlayer;
import androidx.media3.exoplayer.ExoPlaybackException;
import androidx.media3.exoplayer.ExoTimeoutException;
import androidx.media3.common.PlaybackException;
import androidx.media3.exoplayer.mediacodec.MediaCodecSelector;
import androidx.media3.exoplayer.mediacodec.MediaCodecInfo;
import java.lang.reflect.Constructor;
import java.lang.reflect.Field;
import java.lang.reflect.Method;
import java.lang.reflect.Proxy;
import java.time.Duration;
import java.util.ArrayList;
import java.util.Collections;
import java.util.Arrays;
import java.util.List;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import org.junit.Test;
import org.junit.runner.RunWith;
import org.robolectric.Robolectric;
import org.robolectric.RobolectricTestRunner;
import org.robolectric.android.controller.ActivityController;
import org.robolectric.annotation.Config;
import static org.junit.Assert.*;
import static org.robolectric.Shadows.shadowOf;

@RunWith(RobolectricTestRunner.class)
@Config(sdk = 28)
public class CameraTileTest {
    private static final String GRID = "rtsp://example.invalid/sub", MAIN = "rtsp://example.invalid/main";
    private static final class LiveGrid implements GridVideoSession {
        final android.view.View view; int closes; Runnable complete; boolean overlay = true;
        LiveGrid(Activity a) { view = new android.view.View(a); }
        public android.view.View view() { return view; }
        public void start(String uri, Listener callbacks) { fail("A retained preview must not reconnect"); }
        public Stats stats() { return new Stats(100, 100, 0, 1000, 640, 360); }
        public boolean supportsLivePreview() { return overlay; }
        public void close(Runnable done) { closes++; complete = done; }
        void finishClose() { if (complete != null) { Runnable done = complete; complete = null; done.run(); } }
    }
    private CameraTile warm(Activity a, LiveGrid grid) throws Exception {
        CameraTile tile = new CameraTile(a, "Warm camera", false, true, true);
        tile.configureStartup(new StartupCoordinator(new StartupCoordinator.Scheduler() {
            public void post(Runnable task, long delay) { }
            public void remove(Runnable task) { }
        }, 2, 20000), "warm-camera");
        tile.addView(grid.view(), 0); a.setContentView(tile);
        VideoProgress progress = new VideoProgress(SystemClock.elapsedRealtime());
        progress.frame(SystemClock.elapsedRealtime()); progress.rendered(SystemClock.elapsedRealtime());
        field("progress").set(tile, progress); field("gridSession").set(tile, grid);
        field("firstFrame").setBoolean(tile, true); field("requestedUri").set(tile, GRID); field("activeUri").set(tile, GRID);
        return tile;
    }
    @Test public void tvNeverTakesThePhonePinnedMainRoute() {
        assertTrue(BuildConfig.TV_INTERFACE);
        assertFalse(CameraTile.phoneNativeMain(BuildConfig.TV_INTERFACE, false, true, true, false, "rtsp://192.0.2.10:554/main"));
    }
    @Test public void liveGridStaysAttachedUntilTheMainActuallyRendersAndIsReleasedOnce() throws Exception {
        ActivityController<Activity> c = Robolectric.buildActivity(Activity.class).setup(); LiveGrid grid = new LiveGrid(c.get());
        CameraTile tile = warm(c.get(), grid);
        try {
            assertTrue(tile.prepareMainFromGrid(MAIN, GRID)); Object queued = field("startup").get(tile);
            tile.playHardwareMainOrGrid(MAIN, GRID); assertSame("The center request reuses the prepared main", queued, field("startup").get(tile));
            assertTrue(hardwarePolicy(tile)); assertTrue(field("hardwareMainRequest").getBoolean(tile));
            assertSame(tile, grid.view().getParent()); assertEquals(0, grid.closes); assertFalse(tile.usesNativeGrid());
            assertFalse(tile.usesTexture()); assertSame(grid, field("previewSession").get(tile));
            androidx.media3.ui.PlayerView surface = (androidx.media3.ui.PlayerView) field("surface").get(tile);
            assertTrue(surface.getVideoSurfaceView() instanceof android.view.SurfaceView);
            assertTrue(tile.indexOfChild(surface) < tile.indexOfChild(grid.view()));
            int[] released = {0}; ExoPlayer main = fakePlayer(released); field("player").set(tile, main);
            Player.Listener events = listener(tile, main, new VideoProgress(SystemClock.elapsedRealtime()));
            events.onPlaybackStateChanged(Player.STATE_BUFFERING); assertEquals(0, grid.closes);
            events.onRenderedFirstFrame(); assertEquals(1, grid.closes); assertNull(grid.view().getParent());
            assertNull(field("previewSession").get(tile)); assertSame(main, field("player").get(tile));
            events.onRenderedFirstFrame(); assertEquals(1, grid.closes);
            tile.release(); assertEquals(1, released[0]); grid.finishClose();
        } finally { tile.release(); grid.finishClose(); c.pause().stop().destroy(); }
    }
    @Test public void failedMainReusesLiveGridWithoutReconnectOrLosingItsFrameHealth() throws Exception {
        ActivityController<Activity> c = Robolectric.buildActivity(Activity.class).setup(); LiveGrid grid = new LiveGrid(c.get());
        CameraTile tile = warm(c.get(), grid);
        try {
            Object health = field("progress").get(tile); int[] notified = {0}; tile.setMainUnavailableListener(() -> notified[0]++);
            assertTrue(tile.prepareMainFromGrid(MAIN, GRID)); int[] releases = {0}; ExoPlayer main = fakePlayer(releases); field("player").set(tile, main);
            listener(tile, main, new VideoProgress(SystemClock.elapsedRealtime())).onPlayerError(
                    new PlaybackException("test", null, PlaybackException.ERROR_CODE_IO_NETWORK_CONNECTION_FAILED));
            assertEquals(1, releases[0]); assertEquals(1, notified[0]); assertEquals(0, grid.closes);
            assertTrue(tile.usesNativeGrid()); assertTrue(tile.usesTexture()); assertSame(grid, field("gridSession").get(tile));
            assertSame(health, field("progress").get(tile)); assertEquals(GRID, field("requestedUri").get(tile));
            assertNull(field("retry").get(tile)); assertNull(field("surface").get(tile));
            tile.play(GRID, false); assertSame(grid, field("gridSession").get(tile)); assertEquals(0, grid.closes);
        } finally { tile.release(); assertEquals(1, grid.closes); grid.finishClose(); c.pause().stop().destroy(); }
    }
    @Test public void cancellingOrReplacingAnUpgradeReleasesItsPreviewAndQueuedMain() throws Exception {
        for (boolean replace : new boolean[]{false, true}) {
            ActivityController<Activity> c = Robolectric.buildActivity(Activity.class).setup(); LiveGrid grid = new LiveGrid(c.get());
            CameraTile tile = warm(c.get(), grid);
            try {
                assertTrue(tile.prepareMainFromGrid(MAIN, GRID)); Object queued = field("startup").get(tile);
                if (replace) tile.playHardwareMainOrGrid("rtsp://example.invalid/other-main", GRID); else tile.release();
                assertEquals(1, grid.closes); assertNull(field("previewSession").get(tile)); assertNull(grid.view().getParent());
                assertNotSame(queued, field("startup").get(tile)); grid.finishClose();
                tile.release(); assertEquals(1, grid.closes); assertNull(field("startup").get(tile));
            } finally { tile.release(); grid.finishClose(); c.pause().stop().destroy(); }
        }
    }
    @Test public void staleGridAndIdenticalStreamUrisDoNotStartAWarmUpgrade() throws Exception {
        ActivityController<Activity> c = Robolectric.buildActivity(Activity.class).setup(); LiveGrid grid = new LiveGrid(c.get());
        CameraTile tile = warm(c.get(), grid);
        try {
            grid.overlay = false; assertFalse(tile.prepareMainFromGrid(MAIN, GRID)); grid.overlay = true;
            assertFalse(tile.prepareMainFromGrid(GRID, GRID));
            field("progress").set(tile, new VideoProgress(SystemClock.elapsedRealtime() - 5000));
            assertFalse(tile.prepareMainFromGrid(MAIN, GRID)); assertSame(grid, field("gridSession").get(tile));
            assertTrue(tile.usesNativeGrid()); assertNull(field("surface").get(tile)); assertEquals(0, grid.closes);
        } finally { tile.release(); grid.finishClose(); c.pause().stop().destroy(); }
    }
    @Test public void aFrozenPreviewIsNotLabelledLiveWhileTheMainIsPending() throws Exception {
        ActivityController<Activity> c = Robolectric.buildActivity(Activity.class).setup(); LiveGrid grid = new LiveGrid(c.get());
        CameraTile tile = warm(c.get(), grid);
        try {
            TextView status = (TextView) field("status").get(tile);
            assertTrue(tile.prepareMainFromGrid(MAIN, GRID)); assertEquals("Live", status.getText().toString());
            shadowOf(Looper.getMainLooper()).idleFor(Duration.ofSeconds(4)); assertEquals("Live", status.getText().toString());
            // No preview frames for the promotion freshness window: the frozen picture is no longer called live.
            shadowOf(Looper.getMainLooper()).idleFor(Duration.ofSeconds(2));
            assertTrue(status.getText().toString().startsWith("Waiting to connect"));
            // Relabelled only: closing it here would raise the retirement barrier ahead of the queued main.
            assertSame(grid, field("previewSession").get(tile)); assertEquals(0, grid.closes);
            ((VideoProgress) field("previewProgress").get(tile)).frame(SystemClock.elapsedRealtime());
            shadowOf(Looper.getMainLooper()).idleFor(Duration.ofSeconds(1)); assertEquals("Live", status.getText().toString());
        } finally { tile.release(); grid.finishClose(); c.pause().stop().destroy(); }
    }
    @Test public void aFailedMainDoesNotRestoreAPreviewThatStoppedUpdating() throws Exception {
        ActivityController<Activity> c = Robolectric.buildActivity(Activity.class).setup(); LiveGrid grid = new LiveGrid(c.get());
        CameraTile tile = warm(c.get(), grid);
        try {
            int[] notified = {0}; tile.setMainUnavailableListener(() -> notified[0]++);
            assertTrue(tile.prepareMainFromGrid(MAIN, GRID)); int[] releases = {0}; ExoPlayer main = fakePlayer(releases); field("player").set(tile, main);
            // Silent past the 5-second promotion rule, well short of the 20-second stall rule.
            shadowOf(Looper.getMainLooper()).idleFor(Duration.ofSeconds(6));
            listener(tile, main, new VideoProgress(SystemClock.elapsedRealtime())).onPlayerError(
                    new PlaybackException("test", null, PlaybackException.ERROR_CODE_IO_NETWORK_CONNECTION_FAILED));
            assertEquals(1, releases[0]); assertEquals(1, notified[0]); assertEquals(1, grid.closes);
            assertNull(field("previewSession").get(tile)); assertNull(field("gridSession").get(tile)); assertFalse(tile.usesNativeGrid());
            assertTrue(field("fallbackActive").getBoolean(tile)); assertNotNull(field("retry").get(tile));
            assertNotEquals("Live", ((TextView) field("status").get(tile)).getText().toString());
        } finally { tile.release(); grid.finishClose(); c.pause().stop().destroy(); }
    }
    private Tracks videoTracks(int width, int height, int support, boolean selected) {
        Format format = new Format.Builder().setSampleMimeType(MimeTypes.VIDEO_H265).setWidth(width).setHeight(height).build();
        return new Tracks(Collections.singletonList(new Tracks.Group(new TrackGroup("video", format), false, new int[]{support}, new boolean[]{selected})));
    }
    @Test public void knownWideRendererFormatKeepsItsReasonWhenDimensionsArriveLate() throws Exception {
        ActivityController<Activity> controller = Robolectric.buildActivity(Activity.class).setup();
        CameraTile tile = new CameraTile(controller.get(), "Panorama");
        String oldModel = android.os.Build.MODEL, oldManufacturer = android.os.Build.MANUFACTURER; int oldSdk = android.os.Build.VERSION.SDK_INT;
        try {
            tile.playHardwareMainOrGrid("rtsp://example.invalid/main", "rtsp://example.invalid/sub");
            ExoPlayer player = fakePlayer(new int[]{0}); field("player").set(tile, player);
            Player.Listener events = listener(tile, player, new VideoProgress(SystemClock.elapsedRealtime()));
            org.robolectric.util.ReflectionHelpers.setStaticField(android.os.Build.class, "MODEL", "AFTKM");
            org.robolectric.util.ReflectionHelpers.setStaticField(android.os.Build.class, "MANUFACTURER", "Amazon");
            org.robolectric.util.ReflectionHelpers.setStaticField(android.os.Build.VERSION.class, "SDK_INT", 30);
            Format format = new Format.Builder().setSampleMimeType(MimeTypes.VIDEO_H265).setWidth(4608).setHeight(1728).build();
            events.onPlayerError(ExoPlaybackException.createForRenderer(new IllegalStateException(), "video", 0, format,
                    C.FORMAT_EXCEEDS_CAPABILITIES, false, PlaybackException.ERROR_CODE_DECODER_INIT_FAILED));
            assertTrue(tile.mainFormatRejected()); assertEquals("rtsp://example.invalid/sub", field("activeUri").get(tile));
        } finally {
            org.robolectric.util.ReflectionHelpers.setStaticField(android.os.Build.class, "MODEL", oldModel);
            org.robolectric.util.ReflectionHelpers.setStaticField(android.os.Build.class, "MANUFACTURER", oldManufacturer);
            org.robolectric.util.ReflectionHelpers.setStaticField(android.os.Build.VERSION.class, "SDK_INT", oldSdk);
            tile.release(); controller.pause().stop().destroy();
        }
    }
    @Test public void enlargedHardwareTracksDoNotExceedCapabilitiesButOrdinaryPlaybackRetainsItsPolicy() {
        ActivityController<Activity> controller = Robolectric.buildActivity(Activity.class).setup();
        try {
            DefaultTrackSelector selector = new DefaultTrackSelector(controller.get());
            CameraTile.configureVideoTracks(selector, true); assertFalse(selector.getParameters().exceedRendererCapabilitiesIfNecessary);
            CameraTile.configureVideoTracks(selector, false); assertTrue(selector.getParameters().exceedRendererCapabilitiesIfNecessary);
        } finally { controller.pause().stop().destroy(); }
    }
    @Test public void unsupportedTrackDetectionWaitsForVideoAndAcceptsSupportedFourK() {
        assertFalse(CameraTile.unsupportedVideoTracks(Tracks.EMPTY));
        assertFalse(CameraTile.unsupportedVideoTracks(videoTracks(3840, 2160, C.FORMAT_HANDLED, true)));
        assertFalse(CameraTile.unsupportedVideoTracks(videoTracks(3840, 2160, C.FORMAT_HANDLED, false)));
        assertTrue(CameraTile.unsupportedVideoTracks(videoTracks(4608, 1728, C.FORMAT_EXCEEDS_CAPABILITIES, false)));
        Tracks audio = new Tracks(Collections.singletonList(new Tracks.Group(new TrackGroup("audio", new Format.Builder().setSampleMimeType(MimeTypes.AUDIO_AAC).build()), false,
                new int[]{C.FORMAT_UNSUPPORTED_TYPE}, new boolean[]{false})));
        assertFalse(CameraTile.unsupportedVideoTracks(audio));
    }
    @Test public void unsupportedMainFallsBackWithReasonAndLateTracksCannotRejectTheNextRequest() throws Exception {
        ActivityController<Activity> controller = Robolectric.buildActivity(Activity.class).setup();
        CameraTile tile = new CameraTile(controller.get(), "Panorama");
        try {
            tile.playHardwareMainOrGrid("rtsp://example.invalid/main", "rtsp://example.invalid/sub");
            int[] releases = {0}; ExoPlayer first = fakePlayer(releases); field("player").set(tile, first);
            Player.Listener events = listener(tile, first, new VideoProgress(SystemClock.elapsedRealtime()));
            events.onTracksChanged(videoTracks(4608, 1728, C.FORMAT_EXCEEDS_CAPABILITIES, false));
            assertTrue(tile.mainFormatRejected()); assertFalse(field("mainStream").getBoolean(tile));
            assertEquals("rtsp://example.invalid/sub", field("activeUri").get(tile)); assertEquals(1, releases[0]);
            Method live = CameraTile.class.getDeclaredMethod("liveStatus"); live.setAccessible(true);
            assertEquals("Live", live.invoke(tile));
            tile.playHardwareMainOrGrid("rtsp://example.invalid/other-main", "rtsp://example.invalid/sub");
            ExoPlayer next = fakePlayer(releases); field("player").set(tile, next);
            events.onTracksChanged(videoTracks(4608, 1728, C.FORMAT_EXCEEDS_CAPABILITIES, false));
            assertSame(next, field("player").get(tile)); assertFalse(tile.mainFormatRejected()); assertNull(field("retry").get(tile));
        } finally { tile.release(); controller.pause().stop().destroy(); }
    }
    @Test public void ordinaryMainDoesNotApplyTheAutomaticWallFallbackPolicy() throws Exception {
        ActivityController<Activity> controller = Robolectric.buildActivity(Activity.class).setup();
        CameraTile tile = new CameraTile(controller.get(), "Ordinary");
        try {
            tile.play("rtsp://example.invalid/main", true); ExoPlayer player = fakePlayer(new int[]{0}); field("player").set(tile, player);
            listener(tile, player, new VideoProgress(SystemClock.elapsedRealtime())).onTracksChanged(videoTracks(4608, 1728, C.FORMAT_EXCEEDS_CAPABILITIES, false));
            assertSame(player, field("player").get(tile)); assertFalse(tile.mainFormatRejected()); assertNull(field("retry").get(tile));
        } finally { tile.release(); controller.pause().stop().destroy(); }
    }
    @Test public void ordinaryMainKeepsTheStandardRendererAndADecoderErrorFallsBackOnceToItsSubstream() throws Exception {
        ActivityController<Activity> controller = Robolectric.buildActivity(Activity.class).setup();
        CameraTile tile = new CameraTile(controller.get(), "Floodlight");
        try {
            tile.configureStartup(queuedOnly(), "floodlight"); tile.playMainOrGrid(MAIN, GRID);
            assertTrue(field("mainStream").getBoolean(tile)); assertEquals(MAIN, field("activeUri").get(tile));
            assertEquals(GRID, field("fallbackUri").get(tile));
            assertFalse("A fallback alone does not select the strict hardware policy", hardwarePolicy(tile));
            int[] releases = {0}; ExoPlayer main = fakePlayer(releases); field("player").set(tile, main);
            Player.Listener events = listener(tile, main, new VideoProgress(SystemClock.elapsedRealtime()));
            // Ordinary track selection: the dense center's format rejection does not apply.
            events.onTracksChanged(videoTracks(4608, 1728, C.FORMAT_EXCEEDS_CAPABILITIES, false));
            assertSame(main, field("player").get(tile)); assertFalse(tile.mainFormatRejected()); assertNull(field("retry").get(tile));
            events.onPlayerError(decoderFailure());
            assertEquals(1, releases[0]); assertNull(field("player").get(tile));
            assertEquals(GRID, field("activeUri").get(tile)); assertTrue(field("fallbackActive").getBoolean(tile));
            assertFalse(field("mainStream").getBoolean(tile)); assertFalse(tile.mainFormatRejected()); assertFalse(hardwarePolicy(tile));
            assertEquals("Main unavailable · switching to grid stream…", status(tile));
            Object fallback = field("retry").get(tile); assertNotNull(fallback);
            events.onPlayerError(decoderFailure()); // The retired main cannot schedule another attempt.
            assertSame(fallback, field("retry").get(tile)); assertEquals(1, releases[0]);
            shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMillis(300));
            assertNull(field("retry").get(tile)); assertNotNull("The substream is queued", field("startup").get(tile));
            // The same request keeps the fallback, including after every substream attempt has stopped.
            tile.playMainOrGrid(MAIN, GRID); assertEquals(GRID, field("activeUri").get(tile));
            Method dispose = CameraTile.class.getDeclaredMethod("disposePlayer"); dispose.setAccessible(true); dispose.invoke(tile);
            tile.playMainOrGrid(MAIN, GRID);
            assertEquals(GRID, field("activeUri").get(tile)); assertFalse(field("mainStream").getBoolean(tile));
            // A failing substream keeps the normal retry rules and never returns to the main.
            ExoPlayer sub = fakePlayer(releases); field("player").set(tile, sub);
            listener(tile, sub, new VideoProgress(SystemClock.elapsedRealtime())).onPlayerError(decoderFailure());
            assertEquals(2, releases[0]); assertEquals(GRID, field("activeUri").get(tile));
            assertTrue(status(tile), status(tile).startsWith("Video decoder unavailable") && status(tile).endsWith("retry in 10 s"));
            shadowOf(Looper.getMainLooper()).idleFor(Duration.ofSeconds(11));
            assertNull(field("retry").get(tile)); assertNotNull(field("startup").get(tile));
            assertEquals(GRID, field("activeUri").get(tile)); assertFalse(field("mainStream").getBoolean(tile));
            // A switch ends the fallback, so opening the main again retries it; so does a release.
            tile.play(GRID, false); assertFalse(field("fallbackActive").getBoolean(tile));
            tile.playMainOrGrid(MAIN, GRID);
            assertTrue(field("mainStream").getBoolean(tile)); assertEquals(MAIN, field("activeUri").get(tile));
            Method retry = CameraTile.class.getDeclaredMethod("scheduleRetry", String.class); retry.setAccessible(true);
            retry.invoke(tile, "Camera stream unavailable"); assertEquals(GRID, field("activeUri").get(tile));
            tile.release(); tile.playMainOrGrid(MAIN, GRID);
            assertTrue(field("mainStream").getBoolean(tile)); assertEquals(MAIN, field("activeUri").get(tile));
            assertFalse(field("fallbackActive").getBoolean(tile));
            String logs = org.robolectric.shadows.ShadowLog.getLogsForTag("FieldviewPlayer").toString();
            assertTrue(logs, logs.contains("event=fallback code=MAIN_STREAM_UNAVAILABLE reason=Video decoder unavailable"));
            assertFalse(logs.contains("rtsp://"));
        } finally { tile.release(); controller.pause().stop().destroy(); }
    }
    @Test public void switchingOrReleasingCancelsAPendingOrdinaryFallback() throws Exception {
        for (boolean release : new boolean[]{false, true}) {
            ActivityController<Activity> controller = Robolectric.buildActivity(Activity.class).setup();
            CameraTile tile = new CameraTile(controller.get(), "Floodlight");
            try {
                tile.configureStartup(queuedOnly(), "floodlight"); tile.playMainOrGrid(MAIN, GRID);
                ExoPlayer main = fakePlayer(new int[]{0}); field("player").set(tile, main);
                listener(tile, main, new VideoProgress(SystemClock.elapsedRealtime())).onPlayerError(decoderFailure());
                assertNotNull(field("retry").get(tile)); assertTrue(field("fallbackActive").getBoolean(tile));
                String other = "rtsp://example.invalid/other-sub";
                if (release) tile.release(); else tile.play(other, false);
                assertNull(field("retry").get(tile)); assertFalse(field("fallbackActive").getBoolean(tile));
                Object current = field("startup").get(tile);
                shadowOf(Looper.getMainLooper()).idleFor(Duration.ofSeconds(1));
                assertSame("The cancelled fallback never starts", current, field("startup").get(tile));
                assertEquals(release ? null : other, field("activeUri").get(tile));
                tile.playMainOrGrid(MAIN, GRID);
                assertTrue(field("mainStream").getBoolean(tile)); assertEquals(MAIN, field("activeUri").get(tile));
            } finally { tile.release(); controller.pause().stop().destroy(); }
        }
    }
    @Test public void identicalMainAndSubstreamUrisPlayTheSubstreamWithoutAFallback() throws Exception {
        ActivityController<Activity> controller = Robolectric.buildActivity(Activity.class).setup();
        CameraTile tile = new CameraTile(controller.get(), "Single stream");
        try {
            tile.configureStartup(queuedOnly(), "single");
            for (boolean center : new boolean[]{false, true}) {
                if (center) tile.playHardwareMainOrGrid(GRID, GRID); else tile.playMainOrGrid(GRID, GRID);
                assertFalse(field("mainStream").getBoolean(tile)); assertNull(field("fallbackUri").get(tile));
                assertEquals(GRID, field("activeUri").get(tile));
                assertFalse(field("hardwareMainRequest").getBoolean(tile)); assertFalse(hardwarePolicy(tile));
                ExoPlayer player = fakePlayer(new int[]{0}); field("player").set(tile, player);
                listener(tile, player, new VideoProgress(SystemClock.elapsedRealtime())).onPlayerError(decoderFailure());
                assertFalse(field("fallbackActive").getBoolean(tile)); assertEquals(GRID, field("activeUri").get(tile));
                assertTrue(status(tile), status(tile).contains("retry in"));
                tile.release();
            }
            assertFalse(org.robolectric.shadows.ShadowLog.getLogsForTag("FieldviewPlayer").toString().contains("event=fallback"));
        } finally { tile.release(); controller.pause().stop().destroy(); }
    }
    @Test public void strictHardwarePolicyFollowsTheCenterRequestRatherThanItsFallback() throws Exception {
        ActivityController<Activity> controller = Robolectric.buildActivity(Activity.class).setup();
        CameraTile tile = new CameraTile(controller.get(), "Center");
        try {
            tile.configureStartup(queuedOnly(), "center"); int[] releases = {0};
            tile.playHardwareMainOrGrid(MAIN, GRID); assertTrue(hardwarePolicy(tile));
            field("player").set(tile, fakePlayer(releases));
            tile.playHardwareMainOrGrid(MAIN, GRID); assertEquals("The same center request is reused", 0, releases[0]);
            // The same camera opened as an ordinary main is a new request: its main restarts with the standard policy.
            tile.playMainOrGrid(MAIN, GRID); assertEquals(1, releases[0]); assertFalse(hardwarePolicy(tile));
            assertTrue(field("mainStream").getBoolean(tile)); assertEquals(GRID, field("fallbackUri").get(tile));
            field("player").set(tile, fakePlayer(releases));
            tile.playHardwareMainOrGrid(MAIN, GRID); assertEquals(2, releases[0]); assertTrue(hardwarePolicy(tile));
            // The center's own fallback substream never runs under the hardware policy.
            ExoPlayer center = fakePlayer(releases); field("player").set(tile, center);
            listener(tile, center, new VideoProgress(SystemClock.elapsedRealtime())).onPlayerError(decoderFailure());
            assertEquals(GRID, field("activeUri").get(tile)); assertTrue(field("fallbackActive").getBoolean(tile));
            assertFalse(hardwarePolicy(tile)); assertTrue(field("hardwareMainRequest").getBoolean(tile));
        } finally { tile.release(); controller.pause().stop().destroy(); }
    }
    @Test public void failedCenterFallsBackOnceAndRerenderDoesNotRetryMain() throws Exception {
        ActivityController<Activity> controller = Robolectric.buildActivity(Activity.class).setup();
        CameraTile tile = new CameraTile(controller.get(), "Center", false, true, false);
        try {
            String main = "rtsp://viewer:example-secret@example.invalid/main", sub = "rtsp://example.invalid/sub";
            tile.playHardwareMainOrGrid(main, sub); // Still queued: no network needed.
            Method retry = CameraTile.class.getDeclaredMethod("scheduleRetry", String.class); retry.setAccessible(true);
            retry.invoke(tile, "Video decoder unavailable");
            assertEquals(sub, field("activeUri").get(tile)); assertFalse(field("mainStream").getBoolean(tile));
            Object queued = field("retry").get(tile);
            tile.playHardwareMainOrGrid(main, sub); assertSame(queued, field("retry").get(tile));
            Method dispose = CameraTile.class.getDeclaredMethod("disposePlayer"); dispose.setAccessible(true); dispose.invoke(tile);
            tile.playHardwareMainOrGrid(main, sub); // Also latched if all substream retries have stopped.
            assertEquals(sub, field("activeUri").get(tile)); assertFalse(field("mainStream").getBoolean(tile));
            tile.playHardwareMainOrGrid("rtsp://example.invalid/other-main", sub);
            assertTrue(field("mainStream").getBoolean(tile));
            String logs = org.robolectric.shadows.ShadowLog.getLogsForTag("FieldviewPlayer").toString();
            assertFalse(logs.contains("example-secret")); assertFalse(logs.contains("rtsp://"));
            tile.release(); assertNull(field("requestedUri").get(tile)); assertNull(field("fallbackUri").get(tile));
            assertFalse(field("hardwareMainRequest").getBoolean(tile));
            tile.playHardwareMainOrGrid(main, sub); assertTrue(field("mainStream").getBoolean(tile));
        } finally { tile.release(); controller.pause().stop().destroy(); }
    }
    @Test public void denseCenterHardwarePolicyExcludesSoftwareWithoutMutatingCodecCache() throws Exception {
        MediaCodecInfo hw = MediaCodecInfo.newInstance("OMX.vendor.hevc", MimeTypes.VIDEO_H265, MimeTypes.VIDEO_H265, null, true, false, true, false, false);
        MediaCodecInfo sw = MediaCodecInfo.newInstance("OMX.google.hevc.decoder", MimeTypes.VIDEO_H265, MimeTypes.VIDEO_H265, null, false, true, false, false, false);
        List<MediaCodecInfo> original = Collections.unmodifiableList(Arrays.asList(sw, hw));
        List<MediaCodecInfo> selected = CameraTile.hardwareOnly((mime, secure, tunneling) -> original)
                .getDecoderInfos(MimeTypes.VIDEO_H265, false, false);
        assertEquals(Collections.singletonList(hw), selected); assertEquals(Arrays.asList(sw, hw), original);
        assertTrue(CameraTile.hardwareOnly((mime, secure, tunneling) -> Collections.singletonList(sw))
                .getDecoderInfos(MimeTypes.VIDEO_H264, false, false).isEmpty());
    }
    @Test public void nativeHealthDistinguishesSizeChangesFromPositionOnlyChanges() throws Exception {
        ActivityController<Activity> controller = Robolectric.buildActivity(Activity.class).setup();
        CameraTile tile = new CameraTile(controller.get(), "Native", false, true, true);
        try {
            tile.layout(0, 0, 480, 270);
            tile.layout(480, 270, 960, 540); // Same dimensions at a different position.
            tile.layout(480, 270, 1440, 810);
            tile.layout(480, 270, 1440, 810);
            android.view.View view = new android.view.View(controller.get());
            field("gridSession").set(tile, new GridVideoSession() {
                public android.view.View view() { return view; }
                public void start(String uri, Listener listener) { }
                public Stats stats() { return new Stats(1, 1, 0, 0, 640, 360); }
                public void close(Runnable complete) { complete.run(); }
            });
            field("progress").set(tile, new VideoProgress(SystemClock.elapsedRealtime()));
            Method log = CameraTile.class.getDeclaredMethod("logVideoHealth", long.class, boolean.class);
            log.setAccessible(true); log.invoke(tile, SystemClock.elapsedRealtime(), false);
            String health = org.robolectric.shadows.ShadowLog.getLogsForTag("FieldviewPlayer").stream()
                    .filter(item -> item.msg.contains("event=health")).reduce((first, last) -> last).orElseThrow().msg;
            assertTrue(health, health.contains("tile_width=960 tile_height=540 tile_resizes=2"));
        } finally { tile.release(); controller.pause().stop().destroy(); }
    }
    @Test public void nativeGridAvoidsAnUnusedMedia3HierarchyAndFloatingRetainsItsSurface() throws Exception {
        ActivityController<Activity> controller = Robolectric.buildActivity(Activity.class).setup();
        try {
            CameraTile nativeTile = new CameraTile(controller.get(), "Native", false, true, true);
            assertTrue(nativeTile.usesNativeGrid());
            assertNull(field("surface").get(nativeTile));
            assertEquals(1, nativeTile.getChildCount()); // Only the status view before native playback starts.
            CameraTile floating = new CameraTile(controller.get(), "Float", true, true, true);
            assertFalse(floating.usesNativeGrid());
            androidx.media3.ui.PlayerView view = (androidx.media3.ui.PlayerView) field("surface").get(floating);
            assertTrue(view.getVideoSurfaceView() instanceof android.view.SurfaceView);
            nativeTile.release(); floating.release();
        } finally { controller.pause().stop().destroy(); }
    }
    @Test public void retiredNativeAttemptCannotCancelTheReplacementStartup() throws Exception {
        ActivityController<Activity> controller=Robolectric.buildActivity(Activity.class).setup();
        CameraTile tile=new CameraTile(controller.get(),"Native test");
        try {
            android.os.Handler handler=new android.os.Handler(Looper.getMainLooper());
            StartupCoordinator c=new StartupCoordinator(new StartupCoordinator.Scheduler(){
                public void post(Runnable task,long delay){handler.postDelayed(task,delay);}
                public void remove(Runnable task){handler.removeCallbacks(task);}
            },1,20000);
            tile.configureStartup(c,"test");
            StartupCoordinator.Ticket old=c.enqueue(false,t->{},()->fail("Old deadline survived retirement"));
            shadowOf(Looper.getMainLooper()).idle();
            Runnable[] done={null};android.view.View view=new android.view.View(controller.get());
            GridVideoSession retiring=new GridVideoSession(){
                public android.view.View view(){return view;}
                public void start(String uri,Listener listener){}
                public Stats stats(){return new Stats(0,0,0,0,0,0);}
                public void close(Runnable callback){done[0]=callback;}
            };
            field("gridSession").set(tile,retiring);field("startup").set(tile,old);field("activeUri").set(tile,"rtsp://old.invalid/sub");
            tile.play("rtsp://new.invalid/sub");Object replacement=field("startup").get(tile);
            shadowOf(Looper.getMainLooper()).idleFor(Duration.ofSeconds(25));assertNull(field("player").get(tile));
            done[0].run();assertSame(replacement,field("startup").get(tile));
            tile.release();shadowOf(Looper.getMainLooper()).idle();assertNull(field("player").get(tile));
        } finally {tile.release();controller.pause().stop().destroy();}
    }
    @Test public void releasedQueuedTileCannotAllocateAPlayerOrRestartOnALaterTick() throws Exception {
        ActivityController<Activity> controller = Robolectric.buildActivity(Activity.class).setup();
        CameraTile tile = new CameraTile(controller.get(), "Test");
        try {
            android.os.Handler handler = new android.os.Handler(Looper.getMainLooper());
            StartupCoordinator c = new StartupCoordinator(new StartupCoordinator.Scheduler() {
                public void post(Runnable task, long delay) { handler.postDelayed(task, delay); }
                public void remove(Runnable task) { handler.removeCallbacks(task); }
            }, 1, 20_000);
            tile.configureStartup(c, "test"); tile.play("rtsp://example.invalid/sub", false);
            Object queued = field("startup").get(tile);
            tile.setFeatured(true); tile.play("rtsp://example.invalid/sub", true);
            assertSame(queued, field("startup").get(tile));
            tile.release(); shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMinutes(2));
            assertNull(field("player").get(tile)); assertNull(field("startup").get(tile)); assertNull(field("retry").get(tile));
        } finally { tile.release(); controller.pause().stop().destroy(); }
    }
    @Test public void textureExperimentCannotAffectFloatingSurface() throws Exception {
        ActivityController<Activity> controller = Robolectric.buildActivity(Activity.class).setup();
        try {
            CameraTile grid = new CameraTile(controller.get(), "Test", false, true);
            CameraTile floating = new CameraTile(controller.get(), "Test", true, true);
            androidx.media3.ui.PlayerView gridView = (androidx.media3.ui.PlayerView) field("surface").get(grid);
            androidx.media3.ui.PlayerView floatView = (androidx.media3.ui.PlayerView) field("surface").get(floating);
            assertTrue(gridView.getVideoSurfaceView() instanceof android.view.TextureView);
            assertTrue(floatView.getVideoSurfaceView() instanceof android.view.SurfaceView);
        } finally { controller.pause().stop().destroy(); }
    }
    private Field field(String name) throws Exception {
        Field field = CameraTile.class.getDeclaredField(name); field.setAccessible(true); return field;
    }
    /** Admission never runs, so a queued attempt opens no player or network connection. */
    private static StartupCoordinator queuedOnly() {
        return new StartupCoordinator(new StartupCoordinator.Scheduler() {
            public void post(Runnable task, long delay) { }
            public void remove(Runnable task) { }
        }, 2, 20000);
    }
    /** Whether the next Media3 attempt uses the strict hardware-main renderer, decoders and track admission. */
    private static boolean hardwarePolicy(CameraTile tile) throws Exception {
        Method method = CameraTile.class.getDeclaredMethod("tvHardwareMain"); method.setAccessible(true);
        return (boolean) method.invoke(tile);
    }
    private String status(CameraTile tile) throws Exception { return ((TextView) field("status").get(tile)).getText().toString(); }
    private static PlaybackException decoderFailure() {
        return new PlaybackException("test", null, PlaybackException.ERROR_CODE_DECODER_INIT_FAILED);
    }
    private ExoPlayer fakePlayer(int[] releases) {
        return (ExoPlayer) Proxy.newProxyInstance(ExoPlayer.class.getClassLoader(), new Class<?>[]{ExoPlayer.class}, (proxy, method, args) -> {
            if (method.getName().equals("release")) releases[0]++;
            if (method.getName().equals("getPlaybackState")) return Player.STATE_READY;
            if (method.getReturnType() == int.class) return 0;
            if (method.getReturnType() == long.class) return 0L;
            if (method.getReturnType() == boolean.class) return false;
            if (method.getReturnType() == float.class) return 0f;
            return null;
        });
    }
    private Player.Listener listener(CameraTile tile, ExoPlayer player, VideoProgress progress) throws Exception {
        Constructor<?> constructor = Class.forName("com.fieldview.tv.CameraTile$1").getDeclaredConstructors()[0];
        constructor.setAccessible(true); Class<?>[] types = constructor.getParameterTypes(); Object[] args = new Object[types.length];
        for (int i = 0; i < types.length; i++) {
            if (types[i] == CameraTile.class) args[i] = tile;
            else if (types[i] == ExoPlayer.class) args[i] = player;
            else if (types[i] == VideoProgress.class) args[i] = progress;
            else throw new AssertionError("Unexpected listener dependency");
        }
        return (Player.Listener) constructor.newInstance(args);
    }
    private void arm(CameraTile tile) throws Exception {
        Method method = CameraTile.class.getDeclaredMethod("armStallTimeout"); method.setAccessible(true); method.invoke(tile);
    }

    @Test public void reentrantReleaseDoesNotReleaseTheSamePlayerTwice() throws Exception {
        ActivityController<Activity> controller = Robolectric.buildActivity(Activity.class).setup();
        try {
            CameraTile tile = new CameraTile(controller.get(), "Camera");
            int[] releases = {0};
            ExoPlayer player = (ExoPlayer) Proxy.newProxyInstance(ExoPlayer.class.getClassLoader(), new Class<?>[]{ExoPlayer.class},
                    (proxy, method, args) -> {
                        if (method.getName().equals("release")) {
                            releases[0]++;
                            if (releases[0] == 1) tile.release();
                        }
                        return null;
                    });
            Field field = CameraTile.class.getDeclaredField("player"); field.setAccessible(true); field.set(tile, player);
            tile.release();
            assertEquals(1, releases[0]);
            assertNull(field.get(tile));
            tile.release();
            assertEquals(1, releases[0]);
        } finally { controller.pause().stop().destroy(); }
    }

    @Test public void readyPlayerThatStopsProducingFramesIsReleasedAndRetried() throws Exception {
        ActivityController<Activity> controller = Robolectric.buildActivity(Activity.class).setup();
        CameraTile tile = new CameraTile(controller.get(), "Offline test");
        try {
            int[] releases = {0}; ExoPlayer player = fakePlayer(releases);
            VideoProgress progress = new VideoProgress(SystemClock.elapsedRealtime());
            field("player").set(tile, player); field("progress").set(tile, progress); field("attempts").setInt(tile, 4);
            Player.Listener events = listener(tile, player, progress); arm(tile);
            progress.frame(SystemClock.elapsedRealtime()); events.onRenderedFirstFrame(); events.onPlaybackStateChanged(Player.STATE_READY);
            assertEquals(4, field("attempts").getInt(tile));
            shadowOf(Looper.getMainLooper()).idleFor(Duration.ofSeconds(20));
            assertNull(field("player").get(tile)); assertNotNull(field("retry").get(tile)); assertEquals(1, releases[0]);
            assertTrue(((TextView) field("status").get(tile)).getText().toString().startsWith("Video stopped updating"));
        } finally { tile.release(); controller.pause().stop().destroy(); }
    }

    @Test public void continuingFramesKeepPlayerAliveAndResetRetryHistoryAfterStability() throws Exception {
        ActivityController<Activity> controller = Robolectric.buildActivity(Activity.class).setup();
        CameraTile tile = new CameraTile(controller.get(), "Offline test");
        try {
            int[] releases = {0}; ExoPlayer player = fakePlayer(releases);
            VideoProgress progress = new VideoProgress(SystemClock.elapsedRealtime());
            field("player").set(tile, player); field("progress").set(tile, progress); field("attempts").setInt(tile, 4);
            Player.Listener events = listener(tile, player, progress); arm(tile); events.onRenderedFirstFrame(); events.onPlaybackStateChanged(Player.STATE_READY);
            field("stalledRecoveries").setInt(tile, 2);
            assertEquals(4, field("attempts").getInt(tile));
            for (int i = 0; i < 8; i++) { progress.frame(SystemClock.elapsedRealtime()); shadowOf(Looper.getMainLooper()).idleFor(Duration.ofSeconds(4)); }
            assertSame(player, field("player").get(tile)); assertEquals(0, releases[0]);
            assertNull(field("retry").get(tile)); assertEquals(0, field("attempts").getInt(tile));
            assertEquals(0, field("stalledRecoveries").getInt(tile));
        } finally { tile.release(); controller.pause().stop().destroy(); }
    }

    @Test public void compatibilityDecoderSelectionChangesOnlyAvcWhenEnabled() throws Exception {
        int[] calls = {0, 0};
        MediaCodecSelector regular = (mime, secure, tunneling) -> { calls[0]++; return Collections.emptyList(); };
        MediaCodecSelector software = (mime, secure, tunneling) -> { calls[1]++; assertTrue(secure); assertFalse(tunneling); return Collections.emptyList(); };
        MediaCodecSelector compatible = CameraTile.decoderSelector(true, regular, software);
        compatible.getDecoderInfos(MimeTypes.VIDEO_H264, true, false);
        compatible.getDecoderInfos(MimeTypes.VIDEO_H265, false, false);
        CameraTile.decoderSelector(false, regular, software).getDecoderInfos(MimeTypes.VIDEO_H264, false, false);
        assertArrayEquals(new int[]{2, 1}, calls);
    }

    @Test public void softwarePreferencePreservesOrderWithinGroupsAndDoesNotMutateCachedCodecList() throws Exception {
        MediaCodecInfo hardware = MediaCodecInfo.newInstance("OMX.vendor.avc", MimeTypes.VIDEO_H264, MimeTypes.VIDEO_H264, null, true, false, true, false, false);
        MediaCodecInfo software = MediaCodecInfo.newInstance("OMX.google.h264.decoder", MimeTypes.VIDEO_H264, MimeTypes.VIDEO_H264, null, false, true, false, false, false);
        List<MediaCodecInfo> original = Collections.unmodifiableList(Arrays.asList(hardware, software));
        List<MediaCodecInfo> ordered = CameraTile.softwareFirst((mime, secure, tunneling) -> original).getDecoderInfos(MimeTypes.VIDEO_H264, false, false);
        assertEquals(Arrays.asList(software, hardware), ordered);
        assertEquals(Arrays.asList(hardware, software), original);
    }

    @Test public void threeUnrecoveredStallsStopInsteadOfAccumulatingPlayersForever() throws Exception {
        ActivityController<Activity> controller = Robolectric.buildActivity(Activity.class).setup();
        CameraTile tile = new CameraTile(controller.get(), "Offline test");
        try {
            int[] releases = {0};
            for (int i = 0; i < 3; i++) {
                ExoPlayer player = fakePlayer(releases); VideoProgress progress = new VideoProgress(SystemClock.elapsedRealtime());
                field("player").set(tile, player); field("progress").set(tile, progress);
                Player.Listener events = listener(tile, player, progress); arm(tile);
                progress.frame(SystemClock.elapsedRealtime()); events.onRenderedFirstFrame(); events.onPlaybackStateChanged(Player.STATE_READY);
                shadowOf(Looper.getMainLooper()).idleFor(Duration.ofSeconds(20));
                assertNull(field("player").get(tile)); assertEquals(i + 1, releases[0]);
                if (i < 2) {
                    assertNotNull(field("retry").get(tile));
                    Method dispose = CameraTile.class.getDeclaredMethod("disposePlayer"); dispose.setAccessible(true); dispose.invoke(tile);
                }
            }
            assertNull(field("retry").get(tile)); assertNull(field("stalled").get(tile));
            assertTrue(((TextView) field("status").get(tile)).getText().toString().contains("reopen camera"));
            shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMinutes(2)); assertEquals(3, releases[0]);
        } finally { tile.release(); controller.pause().stop().destroy(); }
    }

    /** Application-thread admission whose retirement timers run as the test idles the main looper. */
    private static StartupCoordinator mainThread(int limit) {
        android.os.Handler handler = new android.os.Handler(Looper.getMainLooper());
        return new StartupCoordinator(new StartupCoordinator.Scheduler() {
            public void post(Runnable task, long delay) { handler.postDelayed(task, delay); }
            public void remove(Runnable task) { handler.removeCallbacks(task); }
        }, limit, 20_000);
    }
    private String key(CameraTile tile) throws Exception { return (String) field("startupKey").get(tile); }
    private static void hold(CountDownLatch latch) {
        try { latch.await(30, TimeUnit.SECONDS); } catch (InterruptedException interrupted) { Thread.currentThread().interrupt(); }
    }
    /** Joins on the test thread only; production confirms the exit from the application thread without waiting. */
    private static void awaitExit(PlaybackWorker worker) throws Exception {
        Field field = PlaybackWorker.class.getDeclaredField("thread"); field.setAccessible(true);
        Thread thread = (Thread) field.get(worker); thread.join(5_000);
        assertFalse("The owned playback thread exits", thread.isAlive());
    }
    /** As startPlayer leaves a Media3 attempt, with Media3's release still running on the owned thread. */
    private PlaybackWorker attachBlockedAttempt(CameraTile tile, int[] releases, boolean hardwareMain, CountDownLatch teardown) throws Exception {
        PlaybackWorker worker = PlaybackWorker.start(new TimedSocketFactory(1_000)); assertNotNull(worker);
        new android.os.Handler(worker.looper()).post(() -> hold(teardown));
        field("player").set(tile, fakePlayer(releases)); field("playerWorker").set(tile, worker);
        field("workerHardwareMain").setBoolean(tile, hardwareMain);
        return worker;
    }
    @Test public void aReleasedMedia3AttemptFreesItsSlotButHoldsItsCameraUntilTheOwnedThreadExits() throws Exception {
        ActivityController<Activity> controller = Robolectric.buildActivity(Activity.class).setup();
        CameraTile tile = new CameraTile(controller.get(), "Camera A");
        CountDownLatch teardown = new CountDownLatch(1);
        try {
            StartupCoordinator c = mainThread(1); tile.configureStartup(c, "camera-a");
            StartupCoordinator.Ticket attempt = c.enqueue(key(tile), false, false, t -> { }, () -> fail("The retired attempt's deadline survived"));
            shadowOf(Looper.getMainLooper()).idle(); field("startup").set(tile, attempt);
            int[] releases = {0}; PlaybackWorker worker = attachBlockedAttempt(tile, releases, false, teardown);
            tile.release();
            assertEquals(1, releases[0]); assertNull(field("playerWorker").get(tile)); assertNull(field("startup").get(tile));
            // A tile recreated for the same camera shares its admission identity; another camera does not.
            CameraTile recreated = new CameraTile(controller.get(), "Camera A"), other = new CameraTile(controller.get(), "Camera B");
            recreated.configureStartup(c, "camera-a"); other.configureStartup(c, "camera-b");
            assertEquals(key(tile), key(recreated)); assertNotEquals(key(tile), key(other));
            List<String> starts = new ArrayList<>();
            c.enqueue(key(recreated), false, true, t -> starts.add("same camera"), () -> { });
            StartupCoordinator.Ticket otherStart = c.enqueue(key(other), false, false, t -> starts.add("other camera"), () -> { });
            shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMillis(500));
            assertEquals("The freed slot admits another camera at once", List.of("other camera"), starts);
            teardown.countDown(); awaitExit(worker); otherStart.finish();
            shadowOf(Looper.getMainLooper()).idleFor(Duration.ofSeconds(1));
            assertEquals(List.of("other camera", "same camera"), starts);
            String logs = org.robolectric.shadows.ShadowLog.getLogsForTag("FieldviewPlayer").toString();
            assertFalse("A healthy teardown keeps its sockets", logs.contains("SOCKETS_CANCELLED"));
        } finally { teardown.countDown(); tile.release(); controller.pause().stop().destroy(); }
    }
    @Test public void aRetiringHardwareMainHoldsTheNextCenterButNotGridStarts() throws Exception {
        ActivityController<Activity> controller = Robolectric.buildActivity(Activity.class).setup();
        CameraTile tile = new CameraTile(controller.get(), "Old center");
        CountDownLatch teardown = new CountDownLatch(1);
        try {
            StartupCoordinator c = mainThread(2); tile.configureStartup(c, "camera-a");
            int[] releases = {0}; PlaybackWorker worker = attachBlockedAttempt(tile, releases, true, teardown);
            tile.release(); assertEquals(1, releases[0]);
            CameraTile center = new CameraTile(controller.get(), "New center"), grid = new CameraTile(controller.get(), "Grid");
            center.configureStartup(c, "camera-b"); grid.configureStartup(c, "camera-c");
            List<String> starts = new ArrayList<>();
            c.enqueue(key(center), true, true, t -> starts.add("next center"), () -> { });
            c.enqueue(key(grid), false, false, t -> starts.add("grid"), () -> { });
            shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMillis(500));
            assertEquals("Never two hardware mains, across a camera change", List.of("grid"), starts);
            teardown.countDown(); awaitExit(worker);
            shadowOf(Looper.getMainLooper()).idleFor(Duration.ofSeconds(1));
            assertEquals(List.of("grid", "next center"), starts);
        } finally { teardown.countDown(); tile.release(); controller.pause().stop().destroy(); }
    }
    @Test public void aWorkerWithoutAPlayerIsRetiredWhenTheAttemptFailsBeforeAssignment() throws Exception {
        ActivityController<Activity> controller = Robolectric.buildActivity(Activity.class).setup();
        CameraTile tile = new CameraTile(controller.get(), "Camera A");
        try {
            StartupCoordinator c = mainThread(2); tile.configureStartup(c, "camera-a");
            // startPlayer owns the worker before building the player; a build failure leaves no player.
            PlaybackWorker worker = PlaybackWorker.start(new TimedSocketFactory(1_000)); assertNotNull(worker);
            field("playerWorker").set(tile, worker);
            Method retry = CameraTile.class.getDeclaredMethod("scheduleRetry", String.class); retry.setAccessible(true);
            retry.invoke(tile, "Stream unavailable · check resolution / camera settings");
            assertNull(field("playerWorker").get(tile)); assertNull(field("player").get(tile)); assertNotNull(field("retry").get(tile));
            List<String> starts = new ArrayList<>();
            c.enqueue(key(tile), false, false, t -> starts.add("same camera"), () -> { });
            shadowOf(Looper.getMainLooper()).idle(); assertTrue("Held until the exit is confirmed", starts.isEmpty());
            awaitExit(worker);
            shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMillis(100));
            assertEquals(List.of("same camera"), starts);
        } finally { tile.release(); controller.pause().stop().destroy(); }
    }
    @Test public void rebindingAFloatingTileRetiresUnderTheOldCameraIdentity() throws Exception {
        ActivityController<Activity> controller = Robolectric.buildActivity(Activity.class).setup();
        CameraTile tile = new CameraTile(controller.get(), "Camera A", true);
        CountDownLatch teardown = new CountDownLatch(1);
        try {
            StartupCoordinator coordinator = mainThread(2);
            tile.configureStartup(coordinator, "camera-a");
            String oldKey = key(tile);
            tile.play(GRID, false);
            int[] releases = {0};
            PlaybackWorker worker = attachBlockedAttempt(tile, releases, false, teardown);
            tile.configureStartup(coordinator, "camera-b");
            assertEquals(1, releases[0]);
            List<String> starts = new ArrayList<>();
            coordinator.enqueue(oldKey, false, true, t -> starts.add("old camera"), () -> { });
            coordinator.enqueue(key(tile), false, false, t -> starts.add("new camera"), () -> { });
            shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMillis(100));
            assertEquals(List.of("new camera"), starts);
            teardown.countDown();
            awaitExit(worker);
            shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMillis(200));
            assertEquals(List.of("new camera", "old camera"), starts);
        } finally { teardown.countDown(); tile.release(); controller.pause().stop().destroy(); }
    }
    @Test public void playbackThreadExhaustionRetriesWithTheDecoderShortageBackoff() throws Exception {
        ActivityController<Activity> controller = Robolectric.buildActivity(Activity.class).setup();
        CameraTile tile = new CameraTile(controller.get(), "Camera A");
        try {
            tile.configureStartup(queuedOnly(), "camera-a"); tile.play(GRID, false);
            Method retry = CameraTile.class.getDeclaredMethod("scheduleRetry", String.class); retry.setAccessible(true);
            retry.invoke(tile, CameraTile.PLAYER_UNAVAILABLE);
            assertTrue(status(tile), status(tile).startsWith(CameraTile.PLAYER_UNAVAILABLE) && status(tile).endsWith("retry in 10 s"));
        } finally { tile.release(); controller.pause().stop().destroy(); }
    }
    @Test public void threadExhaustionAlsoDelaysTheMainToGridFallback() throws Exception {
        ActivityController<Activity> controller = Robolectric.buildActivity(Activity.class).setup();
        CameraTile tile = new CameraTile(controller.get(), "Camera A");
        try {
            tile.configureStartup(queuedOnly(), "camera-a");
            tile.playHardwareMainOrGrid("rtsp://192.0.2.10/main", GRID);
            Method retry = CameraTile.class.getDeclaredMethod("scheduleRetry", String.class);
            retry.setAccessible(true);
            retry.invoke(tile, CameraTile.PLAYER_UNAVAILABLE);
            shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMillis(9_999));
            assertNotNull(field("retry").get(tile));
            shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMillis(1));
            assertNull(field("retry").get(tile));
        } finally { tile.release(); controller.pause().stop().destroy(); }
    }
    @Test public void staleMedia3TimeoutsAreRecordedWithFixedCodesAndNeverRetried() throws Exception {
        ActivityController<Activity> controller = Robolectric.buildActivity(Activity.class).setup();
        CameraTile tile = new CameraTile(controller.get(), "Camera A");
        try {
            tile.configureStartup(queuedOnly(), "camera-a"); tile.play(GRID, false);
            ExoPlayer retired = fakePlayer(new int[]{0});
            Player.Listener events = listener(tile, retired, new VideoProgress(SystemClock.elapsedRealtime()));
            events.onPlayerError(ExoPlaybackException.createForUnexpected(
                    new ExoTimeoutException(ExoTimeoutException.TIMEOUT_OPERATION_RELEASE), PlaybackException.ERROR_CODE_TIMEOUT));
            events.onPlayerError(ExoPlaybackException.createForUnexpected(
                    new ExoTimeoutException(ExoTimeoutException.TIMEOUT_OPERATION_DETACH_SURFACE), PlaybackException.ERROR_CODE_TIMEOUT));
            events.onPlayerError(decoderFailure());
            assertNull(field("retry").get(tile)); assertNull(field("player").get(tile));
            List<String> retirements = new ArrayList<>();
            for (org.robolectric.shadows.ShadowLog.LogItem item : org.robolectric.shadows.ShadowLog.getLogsForTag("FieldviewPlayer")) {
                assertNull("No exception text in diagnostics", item.throwable);
                if (item.msg.contains("event=media3_retire")) retirements.add(item.msg.substring(item.msg.indexOf("event=")));
            }
            assertEquals(List.of("event=media3_retire code=RELEASE_TIMEOUT", "event=media3_retire code=DETACH_SURFACE_TIMEOUT"), retirements);
            assertEquals("TIMEOUT", CameraTile.staleTimeoutCode(new PlaybackException("test", null, PlaybackException.ERROR_CODE_TIMEOUT)));
            assertNull(CameraTile.staleTimeoutCode(decoderFailure()));
        } finally { tile.release(); controller.pause().stop().destroy(); }
    }
}
