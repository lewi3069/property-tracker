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
import androidx.media3.common.PlaybackException;
import androidx.media3.exoplayer.mediacodec.MediaCodecSelector;
import androidx.media3.exoplayer.mediacodec.MediaCodecInfo;
import java.lang.reflect.Constructor;
import java.lang.reflect.Field;
import java.lang.reflect.Method;
import java.lang.reflect.Proxy;
import java.time.Duration;
import java.util.Collections;
import java.util.Arrays;
import java.util.List;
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
    @Test public void liveGridStaysAttachedUntilTheMainActuallyRendersAndIsReleasedOnce() throws Exception {
        ActivityController<Activity> c = Robolectric.buildActivity(Activity.class).setup(); LiveGrid grid = new LiveGrid(c.get());
        CameraTile tile = warm(c.get(), grid);
        try {
            assertTrue(tile.prepareMainFromGrid(MAIN, GRID)); tile.playMainOrGrid(MAIN, GRID);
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
                if (replace) tile.playMainOrGrid("rtsp://example.invalid/other-main", GRID); else tile.release();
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
            tile.playMainOrGrid("rtsp://example.invalid/main", "rtsp://example.invalid/sub");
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
            tile.playMainOrGrid("rtsp://example.invalid/main", "rtsp://example.invalid/sub");
            int[] releases = {0}; ExoPlayer first = fakePlayer(releases); field("player").set(tile, first);
            Player.Listener events = listener(tile, first, new VideoProgress(SystemClock.elapsedRealtime()));
            events.onTracksChanged(videoTracks(4608, 1728, C.FORMAT_EXCEEDS_CAPABILITIES, false));
            assertTrue(tile.mainFormatRejected()); assertFalse(field("mainStream").getBoolean(tile));
            assertEquals("rtsp://example.invalid/sub", field("activeUri").get(tile)); assertEquals(1, releases[0]);
            Method live = CameraTile.class.getDeclaredMethod("liveStatus"); live.setAccessible(true);
            assertEquals("Live", live.invoke(tile));
            tile.playMainOrGrid("rtsp://example.invalid/other-main", "rtsp://example.invalid/sub");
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
    @Test public void failedCenterFallsBackOnceAndRerenderDoesNotRetryMain() throws Exception {
        ActivityController<Activity> controller = Robolectric.buildActivity(Activity.class).setup();
        CameraTile tile = new CameraTile(controller.get(), "Center", false, true, false);
        try {
            String main = "rtsp://viewer:example-secret@example.invalid/main", sub = "rtsp://example.invalid/sub";
            tile.playMainOrGrid(main, sub); // Still queued: no network needed.
            Method retry = CameraTile.class.getDeclaredMethod("scheduleRetry", String.class); retry.setAccessible(true);
            retry.invoke(tile, "Video decoder unavailable");
            assertEquals(sub, field("activeUri").get(tile)); assertFalse(field("mainStream").getBoolean(tile));
            Object queued = field("retry").get(tile);
            tile.playMainOrGrid(main, sub); assertSame(queued, field("retry").get(tile));
            Method dispose = CameraTile.class.getDeclaredMethod("disposePlayer"); dispose.setAccessible(true); dispose.invoke(tile);
            tile.playMainOrGrid(main, sub); // Also latched if all substream retries have stopped.
            assertEquals(sub, field("activeUri").get(tile)); assertFalse(field("mainStream").getBoolean(tile));
            tile.playMainOrGrid("rtsp://example.invalid/other-main", sub);
            assertTrue(field("mainStream").getBoolean(tile));
            String logs = org.robolectric.shadows.ShadowLog.getLogsForTag("FieldviewPlayer").toString();
            assertFalse(logs.contains("example-secret")); assertFalse(logs.contains("rtsp://"));
            tile.release(); assertNull(field("requestedUri").get(tile)); assertNull(field("fallbackUri").get(tile));
            tile.playMainOrGrid(main, sub); assertTrue(field("mainStream").getBoolean(tile));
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
}
