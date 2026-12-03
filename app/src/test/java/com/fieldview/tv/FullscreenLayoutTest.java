package com.fieldview.tv;

import android.app.AlertDialog;
import android.content.Intent;
import android.os.Looper;
import android.view.KeyEvent;
import android.view.View;
import android.widget.CheckBox;
import android.widget.TextView;
import androidx.media3.common.PlaybackException;
import androidx.media3.common.Player;
import androidx.media3.exoplayer.ExoPlayer;
import java.lang.reflect.Constructor;
import java.lang.reflect.Field;
import java.lang.reflect.Method;
import java.lang.reflect.Proxy;
import java.time.Duration;
import java.util.Map;
import org.junit.Test;
import org.junit.runner.RunWith;
import org.robolectric.Robolectric;
import org.robolectric.RobolectricTestRunner;
import org.robolectric.RuntimeEnvironment;
import org.robolectric.android.controller.ActivityController;
import org.robolectric.annotation.Config;
import org.robolectric.annotation.Implementation;
import org.robolectric.annotation.Implements;
import org.robolectric.annotation.RealObject;
import org.robolectric.shadows.ShadowAlertDialog;
import static org.junit.Assert.*;
import static org.robolectric.Shadows.shadowOf;

@RunWith(RobolectricTestRunner.class)
@Config(sdk = 28, instrumentedPackages = "com.fieldview.tv",
        shadows = {FullscreenLayoutTest.NoVideo.class, FullscreenLayoutTest.MemoryStore.class})
public class FullscreenLayoutTest {
    // Exercise real rendering, selection, and player reuse without opening network streams or a Keystore.
    @Implements(value = ConfigStore.class, isInAndroidSdk = false)
    public static class MemoryStore {
        static AppConfig saved;
        @Implementation protected AppConfig load() { return saved == null ? new AppConfig() : saved; }
        @Implementation protected void save(AppConfig config) { }
    }

    @Implements(value = CameraTile.class, isInAndroidSdk = false)
    public static class NoVideo extends org.robolectric.shadows.ShadowViewGroup {
        @RealObject CameraTile tile;
        static int starts;
        static java.util.function.Consumer<CameraTile> beforeStart;
        @Implementation protected void startPlayer() throws Exception {
            if (beforeStart != null) beforeStart.accept(tile);
            starts++;
            ExoPlayer player = (ExoPlayer) Proxy.newProxyInstance(ExoPlayer.class.getClassLoader(),
                    new Class<?>[]{ExoPlayer.class}, (proxy, method, args) -> null);
            field(CameraTile.class, "player").set(tile, player);
            Method ready = CameraTile.class.getDeclaredMethod("finishStartup"); ready.setAccessible(true); ready.invoke(tile);
        }
    }

    private static Field field(Class<?> type, String name) throws Exception {
        Field field = type.getDeclaredField(name); field.setAccessible(true); return field;
    }
    private void invoke(MainActivity activity, String name) throws Exception {
        Method method = MainActivity.class.getDeclaredMethod(name); method.setAccessible(true); method.invoke(activity);
        shadowOf(Looper.getMainLooper()).idle();
    }
    @SuppressWarnings("unchecked") private Map<String, CameraTile> tiles(MainActivity activity) throws Exception {
        return (Map<String, CameraTile>) field(MainActivity.class, "tiles").get(activity);
    }
    private ViewSelector selector(MainActivity activity) throws Exception {
        return (ViewSelector) field(MainActivity.class, "selector").get(activity);
    }
    private static Object tileState(CameraTile tile, String name) throws Exception { return field(CameraTile.class, name).get(tile); }
    private static String status(CameraTile tile) throws Exception { return ((TextView) tileState(tile, "status")).getText().toString(); }
    /** Whether the tile's Media3 attempt uses the strict hardware-main renderer, decoders and track admission. */
    private static boolean hardwarePolicy(CameraTile tile) throws Exception {
        Method method = CameraTile.class.getDeclaredMethod("tvHardwareMain"); method.setAccessible(true);
        return (boolean) method.invoke(tile);
    }
    /** Delivers a decoder failure through the tile's real Media3 listener, bound to its current attempt. */
    private static void decoderFailure(CameraTile tile) throws Exception {
        Object attempt = tileState(tile, "player"); assertNotNull("The tile has a started attempt", attempt);
        // Instrumented classes also gain a no-argument constructor; use the one that captures the tile.
        Constructor<?> constructor = null;
        for (Constructor<?> candidate : Class.forName("com.fieldview.tv.CameraTile$1").getDeclaredConstructors())
            if (java.util.Arrays.asList(candidate.getParameterTypes()).contains(CameraTile.class)) constructor = candidate;
        assertNotNull("The Media3 listener captures its tile", constructor);
        constructor.setAccessible(true); Class<?>[] types = constructor.getParameterTypes(); Object[] args = new Object[types.length];
        for (int i = 0; i < types.length; i++) {
            if (types[i] == CameraTile.class) args[i] = tile;
            else if (types[i] == ExoPlayer.class) args[i] = attempt;
            else if (types[i] == VideoProgress.class) args[i] = new VideoProgress(android.os.SystemClock.elapsedRealtime());
            else throw new AssertionError("Unexpected listener dependency");
        }
        ((Player.Listener) constructor.newInstance(args)).onPlayerError(
                new PlaybackException("test", null, PlaybackException.ERROR_CODE_DECODER_INIT_FAILED));
    }
    private static void addThirteenCameraCenter(MainActivity activity, AppConfig config, String model) throws Exception {
        for (int i = 9; i < 13; i++) {
            AppConfig.Camera camera = new AppConfig.Camera(); camera.id = "camera-" + i;
            camera.name = "Camera " + i; camera.host = "192.0.2.10"; config.cameras.add(camera);
        }
        config.textureGrid = true; config.denseGrid = true; config.useMainStream = true; config.highResolutionCenter = true;
        config.spotlightCamera = "camera-1";
        field(MainActivity.class, "playbackLimits").set(activity, PlaybackLimits.forDevice(model, false, true));
    }
    @Test public void freshTvLaunchFillsSelectedLayoutAndBackSurvivesRecreation() throws Exception {
        AppConfig saved = new AppConfig(); saved.visibleCount = 4; saved.useMainStream = false;
        for (int i = 0; i < 4; i++) {
            AppConfig.Camera camera = new AppConfig.Camera(); camera.id = "camera-" + i;
            camera.name = "Camera " + i; camera.host = "192.0.2.10"; saved.cameras.add(camera);
        }
        MemoryStore.saved = saved; NoVideo.starts = 0;
        ActivityController<MainActivity> controller = Robolectric.buildActivity(MainActivity.class).setup().visible().windowFocusChanged(true);
        try {
            shadowOf(Looper.getMainLooper()).idle(); MainActivity activity = controller.get();
            assertFullLayout(activity, 4);
            CameraTile first = tiles(activity).get("camera-0"); int starts = NoVideo.starts;
            activity.onBackPressed(); shadowOf(Looper.getMainLooper()).idle();
            assertEquals(View.VISIBLE, activity.findViewById(R.id.viewer_toolbar).getVisibility());
            assertSame(first, tiles(activity).get("camera-0")); assertEquals(starts, NoVideo.starts);
            controller.recreate(); shadowOf(Looper.getMainLooper()).idle();
            assertEquals(View.VISIBLE, controller.get().findViewById(R.id.viewer_toolbar).getVisibility());
        } finally { controller.pause().stop().destroy(); MemoryStore.saved = null; }
    }
    @Test public void firstLaunchWithNoCamerasKeepsSetupControlsVisible() {
        MemoryStore.saved = null;
        ActivityController<MainActivity> controller = Robolectric.buildActivity(MainActivity.class).setup().visible();
        try {
            shadowOf(Looper.getMainLooper()).idle();
            assertEquals(View.VISIBLE, controller.get().findViewById(R.id.viewer_toolbar).getVisibility());
        } finally { controller.pause().stop().destroy(); }
    }
    @Test public void freshFireTvStickAndShieldLaunchFullscreenAutoWithinTheirBudgets() throws Exception {
        assertFreshTvLaunch("AFTMM", 4); assertFreshTvLaunch("SHIELD Android TV", 9);
    }
    /** A fresh launch with cameras: fullscreen Auto within the device budget; focus, Menu, Pin and Back keep their behavior. */
    private void assertFreshTvLaunch(String model, int live) throws Exception {
        String originalModel = android.os.Build.MODEL;
        org.robolectric.util.ReflectionHelpers.setStaticField(android.os.Build.class, "MODEL", model);
        AppConfig saved = new AppConfig(); saved.visibleCount = 9; saved.useMainStream = false;
        for (int i = 0; i < 9; i++) {
            AppConfig.Camera camera = new AppConfig.Camera(); camera.id = "camera-" + i;
            camera.name = "Camera " + i; camera.host = "192.0.2.10"; saved.cameras.add(camera);
        }
        MemoryStore.saved = saved; NoVideo.starts = 0;
        ActivityController<MainActivity> controller = Robolectric.buildActivity(MainActivity.class).setup().visible().windowFocusChanged(true);
        try {
            shadowOf(Looper.getMainLooper()).idle(); MainActivity activity = controller.get();
            assertEquals(model, live, ((PlaybackLimits) field(MainActivity.class, "playbackLimits").get(activity)).maxVisible);
            assertEquals(ViewSelector.AUTO, selector(activity).snapshot(0).mode);
            assertFullLayout(activity, live); assertEquals(live, NoVideo.starts);
            // TV never uses the phone's portrait Auto rows.
            assertEquals(0, selector(activity).portraitAuto());
            assertFalse(field(CameraWall.class, "stacked").getBoolean(activity.findViewById(R.id.camera_wall)));
            // Remote focus alone shows a neutral ring; unfocused and featured tiles have no outline.
            CameraTile first = tiles(activity).get("camera-0"); first.requestFocus(); assertTrue(first.hasFocus());
            assertFocusOverlay(first);
            long now = org.robolectric.shadows.ShadowSystemClock.currentTimeMillis();
            selector(activity).activity("camera-1", now, now + 30_000); invoke(activity, "render");
            assertTrue(selector(activity).snapshot(now).featured.contains("camera-1"));
            for (CameraTile tile : tiles(activity).values()) if (!tile.hasFocus()) assertPlainBlack(tile);
            selector(activity).clearActivity("camera-1", now); invoke(activity, "render"); assertFullLayout(activity, live);
            assertTrue(activity.onKeyDown(KeyEvent.KEYCODE_MENU, new KeyEvent(KeyEvent.ACTION_DOWN, KeyEvent.KEYCODE_MENU)));
            AlertDialog layout = ShadowAlertDialog.getLatestAlertDialog(); assertTrue(layout.isShowing()); layout.dismiss();
            activity.onBackPressed(); measure(activity);
            assertFalse(activity.isFinishing()); assertEquals(View.VISIBLE, activity.findViewById(R.id.viewer_toolbar).getVisibility());
            assertSame(first, tiles(activity).get("camera-0")); assertEquals(live, tiles(activity).size()); assertEquals(live, NoVideo.starts);
            first.performClick(); measure(activity); first.requestFocus();
            assertEquals(ViewSelector.PIN, selector(activity).snapshot(0).mode); assertTrue(first.hasFocus());
            assertPlainBlack(first); // Single-camera fullscreen shows no focus outline.
            activity.onBackPressed(); measure(activity);
            assertEquals(ViewSelector.AUTO, selector(activity).snapshot(0).mode); assertFalse(activity.isFinishing());
        } finally {
            controller.pause().stop().destroy(); MemoryStore.saved = null;
            org.robolectric.util.ReflectionHelpers.setStaticField(android.os.Build.class, "MODEL", originalModel);
        }
    }
    private static void assertPlainBlack(CameraTile tile) {
        assertTrue(tile.getBackground() instanceof android.graphics.drawable.ColorDrawable);
        assertEquals(android.graphics.Color.BLACK, ((android.graphics.drawable.ColorDrawable) tile.getBackground()).getColor());
        assertTrue(tile.getForeground() == null || tile.getForeground().getAlpha() == 0);
    }
    private static void assertFocusOverlay(CameraTile tile) {
        assertTrue(tile.getForeground() instanceof android.graphics.drawable.GradientDrawable);
        assertEquals(255, tile.getForeground().getAlpha());
        assertEquals(CameraTile.FOCUS_INDICATOR,
                shadowOf((android.graphics.drawable.GradientDrawable) tile.getForeground()).getStrokeColor());
        assertEquals(0, tile.getPaddingLeft()); assertEquals(0, tile.getPaddingTop());
        assertEquals(0, tile.getPaddingRight()); assertEquals(0, tile.getPaddingBottom());
    }
    private ActivityController<MainActivity> open(int count, String model) throws Exception {
        org.robolectric.util.ReflectionHelpers.setStaticField(android.os.Build.class, "MODEL", model);
        NoVideo.starts = 0;
        Intent intent = new Intent(RuntimeEnvironment.getApplication(), MainActivity.class)
                .putExtra(MainActivity.EXTRA_SETUP_ONLY, true);
        ActivityController<MainActivity> controller = Robolectric.buildActivity(MainActivity.class, intent).create();
        MainActivity activity = controller.get(); AppConfig config = new AppConfig();
        config.visibleCount = count; config.useMainStream = false; config.fastMotion = false; // Existing timing cases exercise Calm mode.
        for (int i = 0; i < 9; i++) {
            AppConfig.Camera camera = new AppConfig.Camera(); camera.id = "camera-" + i;
            camera.name = "Camera " + i; camera.host = "192.0.2.10"; config.cameras.add(camera);
        }
        field(MainActivity.class, "config").set(activity, config);
        field(MainActivity.class, "playbackLimits").set(activity, PlaybackLimits.forDevice(model, false));
        invoke(activity, "resetSelector");
        controller.start().resume().visible().windowFocusChanged(true);
        return controller;
    }
    @Test public void catalogEditsReuseUnchangedPlayersAndKeepAValidPinnedCamera() throws Exception {
        ActivityController<MainActivity> controller = open(2, "SHIELD");
        try {
            MainActivity activity = controller.get(); field(MainActivity.class,"setupOnly").set(activity,false); invoke(activity,"render");
            CameraTile original = tiles(activity).get("camera-0"); int starts = NoVideo.starts;
            AppConfig config = (AppConfig) field(MainActivity.class,"config").get(activity);
            config.cameras.get(8).name = "Hidden camera renamed"; invoke(activity,"resetSelector"); invoke(activity,"render");
            assertSame(original,tiles(activity).get("camera-0")); assertEquals(starts,NoVideo.starts);
            selector(activity).setMode(ViewSelector.PIN,"camera-0"); invoke(activity,"render");
            config.cameras.get(0).name = "Renamed visible camera"; invoke(activity,"resetSelector"); invoke(activity,"render");
            assertSame(original,tiles(activity).get("camera-0")); assertEquals(starts,NoVideo.starts);
            assertEquals(ViewSelector.PIN,selector(activity).snapshot(System.currentTimeMillis()).mode);
            assertEquals("Enlarge Renamed visible camera",original.getContentDescription());
            config.cameras.get(0).subPath = "/changed"; invoke(activity,"resetSelector"); invoke(activity,"render");
            assertEquals(starts+1,NoVideo.starts);
            config.cameras.get(0).enabled=false; invoke(activity,"resetSelector"); invoke(activity,"render");
            assertFalse(tiles(activity).containsKey("camera-0"));
        } finally { controller.pause().stop().destroy(); }
    }

    @Test public void homeAssistantAnimalPriorityCanBeReachedAndSavedWithTheTvRemote() throws Exception {
        ActivityController<MainActivity> controller = open(2, "SHIELD");
        try {
            MainActivity activity = controller.get(); invoke(activity, "showMqtt");
            android.app.Dialog dialog = org.robolectric.shadows.ShadowDialog.getLatestDialog();
            CheckBox animals = dialog.findViewById(R.id.mqtt_animal_priority);
            assertFalse(animals.isChecked());
            assertTrue(animals.isFocusableInTouchMode());
            assertSame(animals, dialog.getCurrentFocus());
            View site = dialog.findViewById(animals.getNextFocusDownId());
            assertTrue(site instanceof android.widget.EditText);
            assertEquals(animals.getId(), site.getNextFocusUpId());
            assertTrue(site.requestFocus());
            assertSame(animals, site.focusSearch(View.FOCUS_UP));
            assertTrue(animals.requestFocus());
            dialog.dispatchKeyEvent(new KeyEvent(KeyEvent.ACTION_DOWN, KeyEvent.KEYCODE_DPAD_CENTER));
            dialog.dispatchKeyEvent(new KeyEvent(KeyEvent.ACTION_UP, KeyEvent.KEYCODE_DPAD_CENTER));
            shadowOf(Looper.getMainLooper()).idle();
            assertTrue(animals.isChecked());
            dialog.findViewById(R.id.form_save).performClick(); shadowOf(Looper.getMainLooper()).idle();
            assertFalse(dialog.isShowing()); assertTrue(((AppConfig) field(MainActivity.class, "config").get(activity)).animalPriority);
            long now = System.currentTimeMillis();
            selector(activity).activity("camera-0", now, now + 30_000, true, false); selector(activity).activity("camera-1", now + 1, now + 30_001);
            assertEquals(java.util.Arrays.asList("camera-0", "camera-1"), selector(activity).snapshot(now + 1).featured);
        } finally { controller.pause().stop().destroy(); }
    }

    private void saveFullLayout(MainActivity activity) throws Exception {
        invoke(activity, "showLayout");
        AlertDialog dialog = ShadowAlertDialog.getLatestAlertDialog();
        ((CheckBox) dialog.findViewById(R.id.layout_fullscreen)).setChecked(true);
        dialog.getButton(AlertDialog.BUTTON_POSITIVE).performClick();
        shadowOf(Looper.getMainLooper()).idle();
    }
    private void measure(MainActivity activity) {
        View root = activity.findViewById(R.id.viewer_root);
        root.measure(View.MeasureSpec.makeMeasureSpec(1920, View.MeasureSpec.EXACTLY),
                View.MeasureSpec.makeMeasureSpec(1080, View.MeasureSpec.EXACTLY));
        root.layout(0, 0, 1920, 1080);
    }
    private void assertFullLayout(MainActivity activity, int count) throws Exception {
        measure(activity);
        CameraWall wall = activity.findViewById(R.id.camera_wall);
        assertEquals(View.GONE, activity.findViewById(R.id.viewer_toolbar).getVisibility());
        assertEquals(View.GONE, activity.findViewById(R.id.viewer_footer).getVisibility());
        assertEquals(1920, wall.getWidth()); assertEquals(1080, wall.getHeight());
        assertEquals(count, wall.getChildCount()); assertEquals(count, tiles(activity).size());
        for (int i = 0; i < count; i++) {
            View tile = wall.getChildAt(i);
            assertTrue(tile.getWidth() > 0); assertTrue(tile.getHeight() > 0);
            assertTrue(tile.getLeft() >= 0 && tile.getRight() <= wall.getWidth());
            assertTrue(tile.getTop() >= 0 && tile.getBottom() <= wall.getHeight());
        }
    }

    @Test public void twoFourAndNineCameraLayoutsFillTheDisplayAndBackReusesPlayers() throws Exception {
        for (int count : new int[]{2, 4, 9}) {
            ActivityController<MainActivity> controller = open(count, "SHIELD");
            try {
                MainActivity activity = controller.get(); saveFullLayout(activity);
                assertFullLayout(activity, count); assertEquals(count, NoVideo.starts);
                CameraTile first = tiles(activity).get("camera-0");
                assertTrue(first.hasFocus()); assertFocusOverlay(first);
                activity.onBackPressed(); measure(activity);
                assertFalse(activity.isFinishing());
                assertEquals(View.VISIBLE, activity.findViewById(R.id.viewer_toolbar).getVisibility());
                assertEquals(View.VISIBLE, activity.findViewById(R.id.viewer_footer).getVisibility());
                assertSame(first, tiles(activity).get("camera-0"));
                assertEquals(count, NoVideo.starts);
            } finally { controller.pause().stop().destroy(); }
        }
    }

    @Test public void pinAndBackReturnToTheSameFullscreenGridAndDirectionsStillNavigateTiles() throws Exception {
        ActivityController<MainActivity> controller = open(4, "SHIELD");
        try {
            MainActivity activity = controller.get(); selector(activity).setMode(ViewSelector.GRID, null);
            saveFullLayout(activity); assertFullLayout(activity, 4);
            CameraTile first = tiles(activity).get("camera-0"); first.requestFocus();
            // ViewRoot performs directional focus navigation after the Activity declines the key.
            assertFalse(activity.dispatchKeyEvent(new KeyEvent(KeyEvent.ACTION_DOWN, KeyEvent.KEYCODE_DPAD_DOWN)));
            View next = first.focusSearch(View.FOCUS_DOWN);
            assertTrue(next instanceof CameraTile); next.requestFocus();
            assertFalse(first.hasFocus());
            assertEquals(ViewSelector.GRID, selector(activity).snapshot(0).mode);
            first.performClick(); measure(activity);
            assertEquals(ViewSelector.PIN, selector(activity).snapshot(0).mode);
            assertEquals(1, tiles(activity).size()); assertEquals(0, first.getPaddingLeft());
            activity.onBackPressed(); assertFullLayout(activity, 4);
            assertEquals(ViewSelector.GRID, selector(activity).snapshot(0).mode);
            invoke(activity, "showLayout");
            View floatButton = ShadowAlertDialog.getLatestAlertDialog().getButton(AlertDialog.BUTTON_NEUTRAL);
            assertTrue(floatButton == null || floatButton.getVisibility() != View.VISIBLE);
        } finally { controller.pause().stop().destroy(); }
    }

    @Test public void fullLayoutCannotBypassTheFourCameraFirestickLimit() throws Exception {
        ActivityController<MainActivity> controller = open(4, "AFTMM");
        try {
            MainActivity activity = controller.get(); saveFullLayout(activity);
            selector(activity).setCapacity(9); invoke(activity, "render");
            assertFullLayout(activity, 4); assertEquals(4, NoVideo.starts);
        } finally { controller.pause().stop().destroy(); }
    }

    @Test public void karatSavedAndRemoteNineFeedRequestsKeepFourSurfacesAndTheFullCatalog() throws Exception {
        ActivityController<MainActivity> controller = open(9, "AFTKM");
        try {
            MainActivity activity = controller.get();
            field(MainActivity.class, "setupOnly").set(activity, false);
            field(MainActivity.class, "layoutFullscreen").set(activity, true);
            invoke(activity, "render");
            assertFullLayout(activity, 4);
            CommandRouter router = (CommandRouter) field(MainActivity.class, "router").get(activity);
            long now = System.currentTimeMillis();
            assertTrue(router.accept("{\"type\":\"layout\",\"max_visible\":9,\"expires_at\":" + (now + 30000) + "}", false, now));
            invoke(activity, "render"); assertFullLayout(activity, 4);
            AppConfig config = (AppConfig) field(MainActivity.class, "config").get(activity);
            assertEquals(9, config.visibleCount);
            saveFullLayout(activity);
            assertEquals(9, ((AppConfig) field(MainActivity.class, "config").get(activity)).visibleCount);
            assertEquals(9, config.cameras.size());
            selector(activity).setMode(ViewSelector.PIN, "camera-8"); invoke(activity, "render");
            assertEquals(1, tiles(activity).size()); assertTrue(tiles(activity).containsKey("camera-8"));
            selector(activity).setMode(ViewSelector.AUTO, null); invoke(activity, "render");
            assertFullLayout(activity, 4);
        } finally { controller.pause().stop().destroy(); }
    }
    @Test public void textureGridHandsOffToSurfaceForSingleCameraAndBackWithoutChangingBudget() throws Exception {
        ActivityController<MainActivity> controller = open(9, "AFTKM");
        try {
            MainActivity activity = controller.get();
            AppConfig config = (AppConfig) field(MainActivity.class, "config").get(activity);
            config.textureGrid = true; field(MainActivity.class, "setupOnly").set(activity, false);
            invoke(activity, "render"); assertEquals(4, tiles(activity).size());
            CameraTile grid = tiles(activity).get("camera-0"); assertTrue(grid.usesTexture());
            grid.performClick(); shadowOf(Looper.getMainLooper()).idle();
            CameraTile single = tiles(activity).get("camera-0");
            assertNotSame(grid, single); assertFalse(single.usesTexture());
            assertNull(field(CameraTile.class, "player").get(grid));
            activity.onBackPressed(); shadowOf(Looper.getMainLooper()).idle();
            assertEquals(4, tiles(activity).size()); assertTrue(tiles(activity).get("camera-0").usesTexture());
            assertNull(field(CameraTile.class, "player").get(single));
        } finally { controller.pause().stop().destroy(); }
    }
    private void assertUnsupportedDenseFlagUsesStandardPlayback(String model, int count) throws Exception {
        ActivityController<MainActivity> controller = open(9, model);
        try {
            MainActivity activity = controller.get();
            AppConfig config = (AppConfig) field(MainActivity.class, "config").get(activity);
            config.textureGrid = true; config.denseGrid = true; config.useMainStream = true;
            field(MainActivity.class, "setupOnly").set(activity, false);
            long now = System.currentTimeMillis(); selector(activity).activity("camera-1", now, now + 30_000);
            invoke(activity, "render");
            assertEquals(count, tiles(activity).size());
            for (CameraTile tile : tiles(activity).values()) assertFalse(tile.usesNativeGrid());
            assertEquals(config.cameras.get(1).streamUri(true), field(CameraTile.class, "activeUri").get(tiles(activity).get("camera-1")));
        } finally { controller.pause().stop().destroy(); }
    }
    @Test public void excludedModelCannotActivateNativePlaybackFromASavedDenseFlag() throws Exception {
        assertUnsupportedDenseFlagUsesStandardPlayback("AFTMM", 4);
    }
    @Test public void legacyStickCannotActivateNativePlaybackFromASavedDenseFlag() throws Exception {
        assertUnsupportedDenseFlagUsesStandardPlayback("AFTT", 2);
    }
    @Test @Config(sdk = 23) public void oldAndroidCannotActivateNativePlaybackFromASavedDenseFlag() throws Exception {
        assertUnsupportedDenseFlagUsesStandardPlayback("AFTKM", 4);
    }
    @Test public void tvManualFocusMainFallsBackOnceToItsSubstreamUntilTheCameraIsOpenedAgain() throws Exception {
        ActivityController<MainActivity> controller = open(4, "SHIELD");
        try {
            MainActivity activity = controller.get(); AppConfig config = (AppConfig) field(MainActivity.class, "config").get(activity);
            config.useMainStream = true; field(MainActivity.class, "setupOnly").set(activity, false); invoke(activity, "render");
            AppConfig.Camera camera = config.cameras.get(1); String main = camera.streamUri(true), sub = camera.streamUri(false);
            assertNotEquals(main, sub);
            tiles(activity).get("camera-1").performClick(); shadowOf(Looper.getMainLooper()).idle();
            assertEquals(ViewSelector.PIN, selector(activity).snapshot(0).mode);
            CameraTile pinned = tiles(activity).get("camera-1");
            assertTrue(pinned.playingMainStream()); assertEquals(main, tileState(pinned, "activeUri"));
            assertEquals(sub, tileState(pinned, "fallbackUri"));
            assertFalse("Manual focus keeps the ordinary main renderer", hardwarePolicy(pinned));
            assertFalse(pinned.usesPhoneNativeMain()); assertNull("No dense-center backoff", tileState(pinned, "mainUnavailable"));
            int starts = NoVideo.starts;
            decoderFailure(pinned);
            assertEquals("Main unavailable · switching to grid stream…", status(pinned));
            shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMillis(300));
            assertEquals("One substream start and no main retry", starts + 1, NoVideo.starts);
            assertEquals(sub, tileState(pinned, "activeUri")); assertFalse(pinned.playingMainStream());
            assertTrue(field(CameraTile.class, "fallbackActive").getBoolean(pinned)); assertFalse(hardwarePolicy(pinned));
            // Rerendering keeps the substream rather than reopening the failed main.
            field(MainActivity.class, "signature").set(activity, ""); invoke(activity, "render");
            assertSame(pinned, tiles(activity).get("camera-1")); assertEquals(sub, tileState(pinned, "activeUri"));
            assertEquals(starts + 1, NoVideo.starts);
            // A failing substream keeps its normal retry rules and never returns to the main.
            decoderFailure(pinned); assertTrue(status(pinned), status(pinned).contains("retry in"));
            shadowOf(Looper.getMainLooper()).idleFor(Duration.ofSeconds(11));
            assertEquals(starts + 2, NoVideo.starts); assertEquals(sub, tileState(pinned, "activeUri"));
            assertFalse(pinned.playingMainStream()); assertEquals(1, tiles(activity).size());
            // Leaving the camera ends the fallback; opening it again retries the main.
            activity.onBackPressed(); shadowOf(Looper.getMainLooper()).idle();
            assertEquals(ViewSelector.AUTO, selector(activity).snapshot(0).mode);
            CameraTile grid = tiles(activity).get("camera-1");
            assertFalse(grid.playingMainStream()); assertNull(tileState(grid, "fallbackUri")); assertEquals(sub, tileState(grid, "activeUri"));
            grid.performClick(); shadowOf(Looper.getMainLooper()).idle();
            CameraTile reopened = tiles(activity).get("camera-1");
            assertTrue(reopened.playingMainStream()); assertEquals(main, tileState(reopened, "activeUri"));
            assertFalse(field(CameraTile.class, "fallbackActive").getBoolean(reopened));
        } finally { controller.pause().stop().destroy(); }
    }
    @Test public void nonDenseFeaturedMainFallsBackOnceWithoutChangingTheOtherFeeds() throws Exception {
        ActivityController<MainActivity> controller = open(4, "SHIELD");
        try {
            MainActivity activity = controller.get(); AppConfig config = (AppConfig) field(MainActivity.class, "config").get(activity);
            config.useMainStream = true; field(MainActivity.class, "setupOnly").set(activity, false); invoke(activity, "render");
            AppConfig.Camera camera = config.cameras.get(1); String main = camera.streamUri(true), sub = camera.streamUri(false);
            long now = org.robolectric.shadows.ShadowSystemClock.currentTimeMillis();
            selector(activity).activity("camera-1", now, now + 120_000); invoke(activity, "render");
            assertEquals("activity", selector(activity).snapshot(now).reason);
            assertTrue(selector(activity).snapshot(now).featured.contains("camera-1")); assertEquals(4, tiles(activity).size());
            CameraTile featured = tiles(activity).get("camera-1");
            assertFalse(featured.usesNativeGrid()); assertTrue(featured.playingMainStream());
            assertEquals(main, tileState(featured, "activeUri")); assertEquals(sub, tileState(featured, "fallbackUri"));
            assertFalse(hardwarePolicy(featured)); assertNull(tileState(featured, "mainUnavailable"));
            for (CameraTile tile : tiles(activity).values()) if (tile != featured) {
                assertFalse(tile.playingMainStream()); assertNull(tileState(tile, "fallbackUri"));
            }
            int starts = NoVideo.starts;
            decoderFailure(featured); shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMillis(300));
            assertEquals(starts + 1, NoVideo.starts); assertEquals(4, tiles(activity).size());
            assertSame(featured, tiles(activity).get("camera-1")); assertEquals(sub, tileState(featured, "activeUri"));
            assertFalse(featured.playingMainStream());
            field(MainActivity.class, "signature").set(activity, ""); invoke(activity, "render");
            assertEquals("Rerendering keeps the fallback", starts + 1, NoVideo.starts); assertEquals(sub, tileState(featured, "activeUri"));
            // Once its motion clears it is demoted, ending the fallback; new motion retries its main.
            selector(activity).clearActivity("camera-1", org.robolectric.shadows.ShadowSystemClock.currentTimeMillis()); invoke(activity, "render");
            assertSame(featured, tiles(activity).get("camera-1")); assertNull(tileState(featured, "fallbackUri"));
            assertFalse(field(CameraTile.class, "fallbackActive").getBoolean(featured));
            now = org.robolectric.shadows.ShadowSystemClock.currentTimeMillis();
            selector(activity).activity("camera-1", now, now + 120_000); invoke(activity, "render");
            assertTrue(featured.playingMainStream()); assertEquals(main, tileState(featured, "activeUri"));
        } finally { controller.pause().stop().destroy(); }
    }
    @Test public void openingAnAutoTileOnItsSubstreamRetriesTheMainWithoutReplacingTheTile() throws Exception {
        ActivityController<MainActivity> controller = open(4, "SHIELD");
        try {
            MainActivity activity = controller.get();
            AppConfig config = (AppConfig) field(MainActivity.class, "config").get(activity);
            config.useMainStream = true;
            config.textureGrid = false;
            field(MainActivity.class, "setupOnly").set(activity, false);
            long now = org.robolectric.shadows.ShadowSystemClock.currentTimeMillis();
            selector(activity).activity("camera-1", now, now + 120_000);
            invoke(activity, "render");
            CameraTile featured = tiles(activity).get("camera-1");
            decoderFailure(featured);
            shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMillis(300));
            assertFalse(featured.playingMainStream());

            featured.performClick();
            shadowOf(Looper.getMainLooper()).idle();
            assertSame(featured, tiles(activity).get("camera-1"));
            assertTrue(featured.playingMainStream());
            assertEquals(config.cameras.get(1).streamUri(true), tileState(featured, "activeUri"));
        } finally { controller.pause().stop().destroy(); }
    }
    @Test public void tvMainIdenticalToItsSubstreamPlaysTheSubstreamWithoutAFallback() throws Exception {
        ActivityController<MainActivity> controller = open(4, "SHIELD");
        try {
            MainActivity activity = controller.get(); AppConfig config = (AppConfig) field(MainActivity.class, "config").get(activity);
            config.useMainStream = true; AppConfig.Camera camera = config.cameras.get(1); camera.mainPath = "";
            String sub = camera.streamUri(false); assertEquals(sub, camera.streamUri(true));
            field(MainActivity.class, "setupOnly").set(activity, false); invoke(activity, "render");
            selector(activity).setMode(ViewSelector.PIN, "camera-1"); invoke(activity, "render");
            CameraTile pinned = tiles(activity).get("camera-1");
            assertFalse(pinned.playingMainStream()); assertEquals(sub, tileState(pinned, "activeUri"));
            assertNull(tileState(pinned, "fallbackUri")); assertFalse(hardwarePolicy(pinned));
            int starts = NoVideo.starts;
            decoderFailure(pinned); assertTrue(status(pinned), status(pinned).contains("retry in"));
            assertFalse(field(CameraTile.class, "fallbackActive").getBoolean(pinned));
            shadowOf(Looper.getMainLooper()).idleFor(Duration.ofSeconds(11));
            assertEquals(starts + 1, NoVideo.starts); assertEquals(sub, tileState(pinned, "activeUri"));
        } finally { controller.pause().stop().destroy(); }
    }
    @Test public void denseCenterKeepsTheHardwarePolicyAndPinningItUsesTheOrdinaryFallback() throws Exception {
        ActivityController<MainActivity> controller = open(13, "AFTKM");
        try {
            MainActivity activity = controller.get(); AppConfig config = (AppConfig) field(MainActivity.class, "config").get(activity);
            addThirteenCameraCenter(activity, config, "AFTKM");
            invoke(activity, "resetSelector"); field(MainActivity.class, "setupOnly").set(activity, false); invoke(activity, "render");
            AppConfig.Camera camera = config.cameras.get(1); String main = camera.streamUri(true), sub = camera.streamUri(false);
            assertEquals(13, tiles(activity).size());
            CameraTile center = tiles(activity).get("camera-1");
            assertFalse(center.usesNativeGrid()); assertTrue(center.playingMainStream()); assertTrue(hardwarePolicy(center));
            assertEquals(sub, tileState(center, "fallbackUri")); assertNotNull("The center keeps its backoff", tileState(center, "mainUnavailable"));
            int mains = 0;
            for (CameraTile tile : tiles(activity).values()) if (tile.playingMainStream()) mains++;
            else { assertTrue(tile.usesNativeGrid()); assertNull(tileState(tile, "fallbackUri")); }
            assertEquals("One hardware main in the dense wall", 1, mains);
            int starts = NoVideo.starts;
            center.performClick(); shadowOf(Looper.getMainLooper()).idle();
            assertEquals(ViewSelector.PIN, selector(activity).snapshot(0).mode);
            CameraTile pinned = tiles(activity).get("camera-1");
            assertSame(center, pinned); assertEquals("The main restarts under the ordinary policy", starts + 1, NoVideo.starts);
            assertTrue(pinned.playingMainStream()); assertEquals(main, tileState(pinned, "activeUri"));
            assertEquals(sub, tileState(pinned, "fallbackUri")); assertFalse(hardwarePolicy(pinned));
            assertNull(tileState(pinned, "mainUnavailable"));
            decoderFailure(pinned); shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMillis(300));
            assertEquals(sub, tileState(pinned, "activeUri")); assertEquals(starts + 2, NoVideo.starts);
            CenterStreamBackoff backoff = (CenterStreamBackoff) field(MainActivity.class, "centerStreamBackoff").get(activity);
            assertFalse("An ordinary fallback does not start the center backoff", backoff.blocked(camera, android.os.SystemClock.elapsedRealtime()));
            // Back on the dense wall it is the center again: a fresh main with the strict hardware policy.
            activity.onBackPressed(); shadowOf(Looper.getMainLooper()).idle();
            assertEquals(13, tiles(activity).size());
            CameraTile returned = tiles(activity).get("camera-1");
            assertFalse(returned.usesNativeGrid()); assertTrue(returned.playingMainStream()); assertTrue(hardwarePolicy(returned));
            assertEquals(main, tileState(returned, "activeUri")); assertNotNull(tileState(returned, "mainUnavailable"));
        } finally { controller.pause().stop().destroy(); }
    }

    // TV-quality relay: fake data only (documentation addresses and an example login).
    private static final String RELAY = "rtsp://viewer:example-relay%40only@192.0.2.30:8554/camera?quality=tv";
    private static void assertNoRelayInLogs() {
        for (org.robolectric.shadows.ShadowLog.LogItem item : org.robolectric.shadows.ShadowLog.getLogs()) {
            String text = item.msg + (item.throwable == null ? "" : item.throwable.toString());
            assertFalse("No relay address in logs", text.contains("192.0.2.3")); assertFalse("No relay login in logs", text.contains("example-relay"));
        }
    }
    /** The EditText that directly follows the label with this text. */
    private static android.widget.EditText fieldAfter(View view, String label) {
        if (!(view instanceof android.view.ViewGroup)) return null;
        android.view.ViewGroup group = (android.view.ViewGroup) view;
        for (int i = 0; i < group.getChildCount(); i++) {
            View child = group.getChildAt(i);
            if (child instanceof TextView && !(child instanceof android.widget.EditText) && label.contentEquals(((TextView) child).getText())
                    && i + 1 < group.getChildCount() && group.getChildAt(i + 1) instanceof android.widget.EditText)
                return (android.widget.EditText) group.getChildAt(i + 1);
            android.widget.EditText nested = fieldAfter(child, label);
            if (nested != null) return nested;
        }
        return null;
    }
    @Test public void tvQualityRelayIsTheOrdinaryTvMainAndFailsStraightToTheOriginalSubstream() throws Exception {
        ActivityController<MainActivity> controller = open(4, "SHIELD");
        try {
            MainActivity activity = controller.get(); AppConfig config = (AppConfig) field(MainActivity.class, "config").get(activity);
            config.useMainStream = true; AppConfig.Camera camera = config.cameras.get(1);
            String direct = camera.streamUri(true), sub = camera.streamUri(false);
            camera.tvQualityUri = RELAY; assertEquals(RELAY, camera.streamUri(true)); assertEquals(sub, camera.streamUri(false));
            field(MainActivity.class, "setupOnly").set(activity, false); invoke(activity, "render");
            // Ordinary Auto: motion features the camera on its relay; every other feed keeps its own substream.
            long now = org.robolectric.shadows.ShadowSystemClock.currentTimeMillis();
            selector(activity).activity("camera-1", now, now + 120_000); invoke(activity, "render");
            assertTrue(selector(activity).snapshot(now).featured.contains("camera-1"));
            CameraTile featured = tiles(activity).get("camera-1");
            assertTrue(featured.playingMainStream()); assertEquals(RELAY, tileState(featured, "activeUri"));
            assertEquals(sub, tileState(featured, "fallbackUri")); assertFalse(hardwarePolicy(featured));
            for (Map.Entry<String, CameraTile> entry : tiles(activity).entrySet()) if (entry.getValue() != featured) {
                assertFalse(entry.getValue().playingMainStream());
                assertEquals(config.cameras.get(Integer.parseInt(entry.getKey().substring(7))).streamUri(false), tileState(entry.getValue(), "activeUri"));
            }
            // Pin keeps the ordinary renderer; a failed relay goes straight to the substream, never the camera's own main.
            featured.performClick(); shadowOf(Looper.getMainLooper()).idle();
            assertEquals(ViewSelector.PIN, selector(activity).snapshot(0).mode);
            CameraTile pinned = tiles(activity).get("camera-1");
            assertTrue(pinned.playingMainStream()); assertEquals(RELAY, tileState(pinned, "activeUri"));
            assertEquals(sub, tileState(pinned, "fallbackUri")); assertFalse(hardwarePolicy(pinned));
            int starts = NoVideo.starts;
            decoderFailure(pinned); shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMillis(300));
            assertEquals("One substream start", starts + 1, NoVideo.starts);
            assertEquals(sub, tileState(pinned, "activeUri")); assertFalse(pinned.playingMainStream());
            assertTrue(field(CameraTile.class, "fallbackActive").getBoolean(pinned));
            // A malformed saved override plays the camera's own main with the same substream fallback.
            camera.tvQualityUri = "rtsp://192.0.2.30:8554/camera#tv"; invoke(activity, "resetSelector"); invoke(activity, "render");
            pinned = tiles(activity).get("camera-1");
            assertTrue(pinned.playingMainStream()); assertEquals(direct, tileState(pinned, "activeUri")); assertEquals(sub, tileState(pinned, "fallbackUri"));
            // With main streams off the relay is never opened.
            camera.tvQualityUri = RELAY; config.useMainStream = false; invoke(activity, "resetSelector"); invoke(activity, "render");
            pinned = tiles(activity).get("camera-1");
            assertFalse(pinned.playingMainStream()); assertEquals(sub, tileState(pinned, "activeUri")); assertNull(tileState(pinned, "fallbackUri"));
            assertNoRelayInLogs();
        } finally { controller.pause().stop().destroy(); }
    }
    @Test public void overviewAspectReportsResizeExistingTilesWithoutRestartingPlayers() throws Exception {
        ActivityController<MainActivity> controller = open(13, "SHIELD Android TV");
        try {
            MainActivity activity = controller.get();
            AppConfig config = (AppConfig) field(MainActivity.class, "config").get(activity);
            addThirteenCameraCenter(activity, config, "SHIELD Android TV");
            invoke(activity, "resetSelector");
            field(MainActivity.class, "setupOnly").set(activity, false);
            field(MainActivity.class, "layoutFullscreen").set(activity, true);
            invoke(activity, "render"); assertFullLayout(activity, 13);
            ViewSelector.Selection selection = selector(activity).snapshot(0);
            CameraTile center = tiles(activity).get(selection.visible.get(0));
            assertTrue(center.playingMainStream());
            center.requestFocus();
            assertFocusOverlay(center);
            int originalHeight = center.getHeight(), starts = NoVideo.starts;
            Method report = CameraTile.class.getDeclaredMethod("reportAspect", int.class, int.class);
            report.setAccessible(true);
            report.invoke(center, 1440, 1080);
            for (int i : new int[]{4, 5, 8}) report.invoke(tiles(activity).get(selection.visible.get(i)), 1536, 576);
            report.invoke(tiles(activity).get(selection.visible.get(12)), 3840, 1080);
            invoke(activity, "render"); assertFullLayout(activity, 13);
            assertTrue(center.getHeight() > originalHeight);
            assertSame(center, tiles(activity).get(selection.visible.get(0)));
            assertTrue(center.hasFocus()); assertFocusOverlay(center);
            assertEquals(starts, NoVideo.starts);
            assertEquals(1, tiles(activity).values().stream().filter(CameraTile::playingMainStream).count());
        } finally { controller.pause().stop().destroy(); }
    }

    @Test public void tvQualityRelayDrivesTheDenseCenterAndItsCooldownWithTheOriginalSubstreamFallback() throws Exception {
        ActivityController<MainActivity> controller = open(13, "AFTKM");
        try {
            MainActivity activity = controller.get(); AppConfig config = (AppConfig) field(MainActivity.class, "config").get(activity);
            addThirteenCameraCenter(activity, config, "AFTKM");
            AppConfig.Camera camera = config.cameras.get(1); camera.mainPath = "";
            String sub = camera.streamUri(false); assertEquals("Without a relay this camera has no distinct main", sub, camera.streamUri(true));
            invoke(activity, "resetSelector"); field(MainActivity.class, "setupOnly").set(activity, false); invoke(activity, "render");
            assertEquals(13, tiles(activity).size()); assertTrue(tiles(activity).get("camera-1").usesNativeGrid());
            // The relay makes the center a distinct main: one strict hardware main, with its perimeter on native substreams.
            camera.tvQualityUri = RELAY; invoke(activity, "resetSelector"); invoke(activity, "render");
            CameraTile center = tiles(activity).get("camera-1");
            assertFalse(center.usesNativeGrid()); assertTrue(center.playingMainStream()); assertTrue(hardwarePolicy(center));
            assertEquals(RELAY, tileState(center, "activeUri")); assertEquals(sub, tileState(center, "fallbackUri"));
            int mains = 0;
            for (CameraTile tile : tiles(activity).values()) if (tile.playingMainStream()) mains++; else assertTrue(tile.usesNativeGrid());
            assertEquals("One hardware main in the dense wall", 1, mains);
            // A failed relay returns the center to its own substream and holds the cooldown for that relay only.
            ((Runnable) field(CameraTile.class, "mainUnavailable").get(center)).run(); shadowOf(Looper.getMainLooper()).idle();
            CameraTile fallback = tiles(activity).get("camera-1");
            assertTrue(fallback.usesNativeGrid()); assertEquals(sub, tileState(fallback, "activeUri"));
            assertTrue(field(CameraTile.class, "mainSuppressed").getBoolean(fallback));
            CenterStreamBackoff backoff = (CenterStreamBackoff) field(MainActivity.class, "centerStreamBackoff").get(activity);
            assertTrue(backoff.blocked(camera, android.os.SystemClock.elapsedRealtime()));
            invoke(activity, "resetSelector"); invoke(activity, "render");
            assertTrue("The cooldown holds across renders", tiles(activity).get("camera-1").usesNativeGrid());
            // A changed relay is a new main and is tried again at once.
            camera.tvQualityUri = "rtsp://192.0.2.31:8554/camera"; invoke(activity, "resetSelector"); invoke(activity, "render");
            CameraTile retried = tiles(activity).get("camera-1");
            assertFalse(retried.usesNativeGrid()); assertTrue(hardwarePolicy(retried));
            assertEquals("rtsp://192.0.2.31:8554/camera", tileState(retried, "activeUri")); assertEquals(sub, tileState(retried, "fallbackUri"));
            assertNoRelayInLogs();
        } finally { controller.pause().stop().destroy(); }
    }
    @Test @org.robolectric.annotation.LooperMode(org.robolectric.annotation.LooperMode.Mode.PAUSED)
    public void fastMotionWarmHandoverOpensTheRelayThatTheCenterThenKeeps() throws Exception {
        ActivityController<MainActivity> controller = open(13, "SHIELD Android TV");
        try {
            MainActivity a = controller.get(); AppConfig c = (AppConfig) field(MainActivity.class, "config").get(a);
            for (int i = 9; i < 13; i++) { AppConfig.Camera cam = new AppConfig.Camera(); cam.id = "camera-" + i; cam.name = cam.id; cam.host = "192.0.2.10"; c.cameras.add(cam); }
            c.textureGrid = c.denseGrid = c.motionLayoutEight = c.multiMotionLayout = c.useMainStream = c.fastMotion = c.highResolutionCenter = true;
            c.spotlightCamera = "camera-1"; AppConfig.Camera camera = c.cameras.get(12); camera.tvQualityUri = RELAY;
            String sub = camera.streamUri(false);
            field(MainActivity.class, "playbackLimits").set(a, PlaybackLimits.forDevice("SHIELD Android TV", false, true));
            invoke(a, "resetSelector"); field(MainActivity.class, "setupOnly").set(a, false); field(MainActivity.class, "layoutFullscreen").set(a, true);
            invoke(a, "render"); assertFullLayout(a, 13);
            CameraTile warm = tiles(a).get("camera-12");
            assertTrue(warm.usesNativeGrid()); assertEquals("The perimeter never opens the relay", sub, tileState(warm, "requestedUri"));
            ((androidx.media3.exoplayer.ExoPlayer) field(CameraTile.class, "player").get(warm)).release(); field(CameraTile.class, "player").set(warm, null);
            View nativeView = new View(a); warm.addView(nativeView, 0); int[] closes = {0};
            GridVideoSession live = new GridVideoSession() {
                public View view() { return nativeView; }
                public void start(String uri, Listener listener) { fail("Existing live grid must not reconnect"); }
                public Stats stats() { return new Stats(100, 100, 0, 1000, 640, 360); }
                public boolean supportsLivePreview() { return true; }
                public void close(Runnable complete) { closes[0]++; complete.run(); }
            };
            VideoProgress health = new VideoProgress(android.os.SystemClock.elapsedRealtime());
            health.frame(android.os.SystemClock.elapsedRealtime()); health.rendered(android.os.SystemClock.elapsedRealtime());
            field(CameraTile.class, "gridSession").set(warm, live); field(CameraTile.class, "progress").set(warm, health); field(CameraTile.class, "firstFrame").setBoolean(warm, true);
            long now = org.robolectric.shadows.ShadowSystemClock.currentTimeMillis(); selector(a).activity("camera-12", now, now + 100000);
            invoke(a, "render"); assertFullLayout(a, 8);
            // The retained preview connects the relay, and the render's own request is the same one: nothing restarts.
            assertSame(warm, tiles(a).get("camera-12")); assertSame(live, field(CameraTile.class, "previewSession").get(warm));
            assertEquals(0, closes[0]); assertFalse(warm.usesNativeGrid()); assertTrue(hardwarePolicy(warm));
            assertEquals(RELAY, tileState(warm, "requestedUri")); assertEquals(RELAY, tileState(warm, "activeUri"));
            assertEquals(sub, tileState(warm, "fallbackUri"));
            assertNoRelayInLogs();
        } finally { controller.pause().stop().destroy(); }
    }
    @Test public void tvCameraFormMasksValidatesAndSavesTheOptionalRelayWhileCopyLeavesItEmpty() throws Exception {
        ActivityController<MainActivity> controller = open(4, "SHIELD");
        try {
            MainActivity activity = controller.get(); AppConfig config = (AppConfig) field(MainActivity.class, "config").get(activity);
            config.cameras.get(1).tvQualityUri = RELAY;
            Method edit = MainActivity.class.getDeclaredMethod("editCamera", int.class); edit.setAccessible(true);
            edit.invoke(activity, 1); shadowOf(Looper.getMainLooper()).idle();
            TvFormDialog dialog = (TvFormDialog) org.robolectric.shadows.ShadowDialog.getLatestDialog();
            View form = dialog.getWindow().getDecorView();
            android.widget.EditText relay = fieldAfter(form, "TV-quality RTSP URL (optional)"), password = fieldAfter(form, "Camera password");
            assertNotNull(relay); assertEquals(RELAY, relay.getText().toString());
            assertEquals("Masked like the camera password", password.getInputType(), relay.getInputType());
            assertEquals(android.text.InputType.TYPE_TEXT_VARIATION_PASSWORD, relay.getInputType() & android.text.InputType.TYPE_MASK_VARIATION);
            assertEquals("rtsp://192.0.2.20:8554/camera", String.valueOf(relay.getHint()));
            // A rejected URL keeps the dialog and the saved camera; the message never repeats the URL or its login.
            relay.setText("rtsp://viewer:example-relay-typo@192.0.2.30:8554/camera#tv");
            dialog.saveButton().performClick(); shadowOf(Looper.getMainLooper()).idle();
            String error = org.robolectric.shadows.ShadowToast.getTextOfLatestToast();
            assertTrue(error, error.startsWith("Enter a TV-quality URL"));
            assertFalse(error.contains("192.0.2.30")); assertFalse(error.contains("example-relay")); assertFalse(error.contains("camera#tv"));
            assertTrue(dialog.isShowing()); assertSame(config, field(MainActivity.class, "config").get(activity));
            assertEquals(RELAY, config.cameras.get(1).tvQualityUri);
            // A valid change is saved trimmed, with the camera's identity, paths and order unchanged.
            String changed = "rtsp://192.0.2.31:8554/camera"; relay.setText("  " + changed + " ");
            dialog.saveButton().performClick(); shadowOf(Looper.getMainLooper()).idle();
            assertFalse(dialog.isShowing());
            AppConfig saved = (AppConfig) field(MainActivity.class, "config").get(activity);
            assertEquals(changed, saved.cameras.get(1).tvQualityUri); assertEquals(9, saved.cameras.size());
            assertEquals("camera-1", saved.cameras.get(1).id); assertEquals("camera-2", saved.cameras.get(2).id);
            assertEquals(config.cameras.get(1).mainPath, saved.cameras.get(1).mainPath); assertEquals(config.cameras.get(1).subPath, saved.cameras.get(1).subPath);
            // Clearing it returns the camera to its own main and drops the saved key.
            edit.invoke(activity, 1); shadowOf(Looper.getMainLooper()).idle();
            dialog = (TvFormDialog) org.robolectric.shadows.ShadowDialog.getLatestDialog();
            relay = fieldAfter(dialog.getWindow().getDecorView(), "TV-quality RTSP URL (optional)"); assertEquals(changed, relay.getText().toString());
            relay.setText(""); dialog.saveButton().performClick(); shadowOf(Looper.getMainLooper()).idle();
            saved = (AppConfig) field(MainActivity.class, "config").get(activity);
            assertEquals("", saved.cameras.get(1).tvQualityUri); assertFalse(saved.toJson().getJSONArray("cameras").getJSONObject(1).has("tvQualityUri"));
            // Copy starts with no relay, so the new camera cannot show the source camera's picture.
            saved.cameras.get(1).tvQualityUri = RELAY;
            Method copy = MainActivity.class.getDeclaredMethod("editCamera", int.class, AppConfig.Camera.class, String.class); copy.setAccessible(true);
            copy.invoke(activity, -1, saved.copyCameraDraft(1), "Copy camera"); shadowOf(Looper.getMainLooper()).idle();
            dialog = (TvFormDialog) org.robolectric.shadows.ShadowDialog.getLatestDialog();
            assertEquals("", fieldAfter(dialog.getWindow().getDecorView(), "TV-quality RTSP URL (optional)").getText().toString());
            dialog.saveButton().performClick(); shadowOf(Looper.getMainLooper()).idle();
            AppConfig copied = (AppConfig) field(MainActivity.class, "config").get(activity);
            assertEquals(10, copied.cameras.size()); assertEquals("camera-1-copy", copied.cameras.get(9).id);
            assertEquals("", copied.cameras.get(9).tvQualityUri); assertEquals(RELAY, copied.cameras.get(1).tvQualityUri);
            assertNoRelayInLogs();
        } finally { controller.pause().stop().destroy(); }
    }
    @Test public void thirteenCameraCenterAndPerimeterFillTheScreenWithoutOverlappingAndPinUsesSurface() throws Exception {
        ActivityController<MainActivity> controller = open(13,"AFTKM");
        try {
            MainActivity activity=controller.get(); AppConfig config=(AppConfig)field(MainActivity.class,"config").get(activity);
            for(int i=9;i<14;i++) { AppConfig.Camera camera=new AppConfig.Camera();camera.id="camera-"+i;camera.name="Camera "+i;camera.host="192.0.2.10";config.cameras.add(camera); }
            config.textureGrid=true;config.denseGrid=true;config.spotlightCamera="camera-1";
            field(MainActivity.class,"playbackLimits").set(activity,PlaybackLimits.forDevice("AFTKM",false,true));
            invoke(activity,"resetSelector");field(MainActivity.class,"setupOnly").set(activity,false);field(MainActivity.class,"layoutFullscreen").set(activity,true);invoke(activity,"render");
            assertFullLayout(activity,13);assertEquals("camera-1",selector(activity).snapshot(System.currentTimeMillis()).visible.get(0));
            CameraTile center=tiles(activity).get("camera-1");assertEquals(480,center.getLeft());assertEquals(270,center.getTop());assertEquals(960,center.getWidth());assertEquals(540,center.getHeight());
            long area=0;java.util.List<android.graphics.Rect> rectangles=new java.util.ArrayList<>();
            for(CameraTile tile:tiles(activity).values()) {
                assertTrue(tile.usesTexture());android.graphics.Rect r=new android.graphics.Rect(tile.getLeft(),tile.getTop(),tile.getRight(),tile.getBottom());
                for(android.graphics.Rect previous:rectangles)assertFalse(android.graphics.Rect.intersects(previous,r));
                rectangles.add(r);area+=(long)r.width()*r.height();
            }
            assertEquals(1920L*1080,area);
            center.performClick();shadowOf(Looper.getMainLooper()).idle();assertFalse(tiles(activity).get("camera-1").usesTexture());
            activity.onBackPressed();shadowOf(Looper.getMainLooper()).idle();assertFullLayout(activity,13);
            config.denseGrid=false; invoke(activity,"showLayout");
            ShadowAlertDialog.getLatestAlertDialog().getButton(AlertDialog.BUTTON_POSITIVE).performClick();shadowOf(Looper.getMainLooper()).idle();
            assertFullLayout(activity,4);
        } finally {controller.pause().stop().destroy();}
    }
    @Test public void highResolutionCenterHandoverReleasesOldMainAndReusesUnaffectedPerimeter() throws Exception {
        ActivityController<MainActivity> controller = open(13, "AFTKM");
        try {
            MainActivity activity = controller.get(); AppConfig config = (AppConfig) field(MainActivity.class, "config").get(activity);
            for (int i = 9; i < 13; i++) {
                AppConfig.Camera camera = new AppConfig.Camera(); camera.id = "camera-" + i;
                camera.name = "Camera " + i; camera.host = "192.0.2.10"; config.cameras.add(camera);
            }
            config.textureGrid = true; config.denseGrid = true; config.useMainStream = true; config.highResolutionCenter = true;
            config.spotlightCamera = "camera-1";
            field(MainActivity.class, "playbackLimits").set(activity, PlaybackLimits.forDevice("AFTKM", false, true));
            invoke(activity, "resetSelector"); field(MainActivity.class, "setupOnly").set(activity, false); invoke(activity, "render");
            CameraTile original = tiles(activity).get("camera-1"), neighbour = tiles(activity).get("camera-5");
            assertFalse(original.usesNativeGrid()); assertFalse(original.usesTexture()); assertTrue(neighbour.usesNativeGrid());
            assertTrue(field(CameraTile.class, "mainStream").getBoolean(original));
            NoVideo.beforeStart = tile -> {
                try { assertNull("Retired main must be released before replacement", field(CameraTile.class, "player").get(original)); }
                catch (Exception e) { throw new AssertionError(e); }
            };
            selector(activity).activity("camera-2", System.currentTimeMillis(), System.currentTimeMillis() + 30000);
            invoke(activity, "render");
            assertSame(neighbour, tiles(activity).get("camera-5"));
            assertTrue(tiles(activity).get("camera-1").usesNativeGrid());
            CameraTile active = tiles(activity).get("camera-2"); assertFalse(active.usesNativeGrid());
            assertTrue(field(CameraTile.class, "mainStream").getBoolean(active));
            NoVideo.beforeStart = null; selector(activity).clearActivity("camera-2", System.currentTimeMillis()); invoke(activity, "render");
            assertNull(field(CameraTile.class, "player").get(active));
            CameraTile returned = tiles(activity).get("camera-1"); assertFalse(returned.usesNativeGrid());
            int starts = NoVideo.starts; selector(activity).setMode(ViewSelector.GRID, null); invoke(activity, "render");
            assertSame(returned, tiles(activity).get("camera-1")); assertEquals(starts, NoVideo.starts);
            assertSame(neighbour, tiles(activity).get("camera-5"));
            ((Runnable) field(CameraTile.class, "mainUnavailable").get(returned)).run(); shadowOf(Looper.getMainLooper()).idle();
            CameraTile fallback = tiles(activity).get("camera-1"); assertTrue(fallback.usesNativeGrid());
            assertTrue(field(CameraTile.class, "mainSuppressed").getBoolean(fallback));
            selector(activity).setMode(ViewSelector.AUTO, null);
            selector(activity).activity("camera-2", System.currentTimeMillis(), System.currentTimeMillis() + 30000); invoke(activity, "render");
            selector(activity).clearActivity("camera-2", System.currentTimeMillis()); selector(activity).setMode(ViewSelector.AUTO, null); invoke(activity, "render");
            assertTrue("Motion return must respect the failed-main cooldown", tiles(activity).get("camera-1").usesNativeGrid());
            invoke(activity, "showLayout"); AlertDialog dialog = ShadowAlertDialog.getLatestAlertDialog();
            CheckBox option = dialog.findViewById(R.id.layout_high_resolution_center); assertTrue(option.isChecked());
            option.setChecked(false); dialog.getButton(AlertDialog.BUTTON_POSITIVE).performClick(); shadowOf(Looper.getMainLooper()).idle();
            AppConfig saved = (AppConfig) field(MainActivity.class, "config").get(activity);
            assertFalse(saved.highResolutionCenter); assertEquals(config.clientId, saved.clientId); assertEquals(13, saved.cameras.size());
            for (CameraTile tile : tiles(activity).values()) assertTrue(tile.usesNativeGrid());
        } finally { NoVideo.beforeStart = null; controller.pause().stop().destroy(); }
    }
    @Test @org.robolectric.annotation.LooperMode(org.robolectric.annotation.LooperMode.Mode.PAUSED)
    public void multiMotionRendersTwoThreeAndFourLargeWithOneMainAndPlayerReuse() throws Exception {
        ActivityController<MainActivity> controller = open(13, "AFTKM");
        try {
            MainActivity activity = controller.get(); AppConfig config = (AppConfig) field(MainActivity.class, "config").get(activity);
            for (int i = 9; i < 13; i++) {
                AppConfig.Camera camera = new AppConfig.Camera(); camera.id = "camera-" + i; camera.name = "Camera " + i;
                camera.host = "192.0.2.10"; config.cameras.add(camera);
            }
            config.textureGrid = config.denseGrid = config.useMainStream = config.motionLayoutEight = config.multiMotionLayout = true;
            config.spotlightCamera = "camera-1";
            field(MainActivity.class, "playbackLimits").set(activity, PlaybackLimits.forDevice("AFTKM", false, true));
            invoke(activity, "resetSelector"); field(MainActivity.class, "setupOnly").set(activity, false);
            field(MainActivity.class, "layoutFullscreen").set(activity, true); invoke(activity, "render"); assertFullLayout(activity, 13);
            long now = org.robolectric.shadows.ShadowSystemClock.currentTimeMillis();
            selector(activity).activity("camera-12", now, now + 120000); invoke(activity, "render"); assertFullLayout(activity, 8);
            CameraTile primary = tiles(activity).get("camera-12"), neighbour = tiles(activity).get("camera-0");
            selector(activity).activity("camera-11", now, now + 120000); invoke(activity, "render"); assertFullLayout(activity, 8);
            org.robolectric.shadows.ShadowSystemClock.advanceBy(java.time.Duration.ofMillis(2100));
            invoke(activity, "render"); assertFullLayout(activity, 10); assertMotionGeometry(activity, 2);
            assertSame(primary, tiles(activity).get("camera-12")); assertSame(neighbour, tiles(activity).get("camera-0"));
            assertTrue(tiles(activity).get("camera-11").usesNativeGrid());
            java.util.Map<String, CameraTile> ten = new java.util.HashMap<>(tiles(activity));
            now = org.robolectric.shadows.ShadowSystemClock.currentTimeMillis();
            selector(activity).activity("camera-10", now, now + 120000); invoke(activity, "render"); assertFullLayout(activity, 10);
            org.robolectric.shadows.ShadowSystemClock.advanceBy(java.time.Duration.ofMillis(2100));
            invoke(activity, "render"); assertFullLayout(activity, 7); assertMotionGeometry(activity, 3);
            now = org.robolectric.shadows.ShadowSystemClock.currentTimeMillis();
            selector(activity).activity("camera-9", now, now + 120000); invoke(activity, "render");
            org.robolectric.shadows.ShadowSystemClock.advanceBy(java.time.Duration.ofMillis(2100));
            invoke(activity, "render"); assertFullLayout(activity, 4); assertMotionGeometry(activity, 4);
            assertSame(primary, tiles(activity).get("camera-12"));
            for (java.util.Map.Entry<String, CameraTile> old : ten.entrySet())
                if (!tiles(activity).containsKey(old.getKey())) assertNull(field(CameraTile.class, "player").get(old.getValue()));
            now = org.robolectric.shadows.ShadowSystemClock.currentTimeMillis();
            for (int i = 9; i < 13; i++) selector(activity).clearActivity("camera-" + i, now);
            invoke(activity, "render"); assertFullLayout(activity, 4);
            org.robolectric.shadows.ShadowSystemClock.advanceBy(java.time.Duration.ofSeconds(15));
            invoke(activity, "render"); assertFullLayout(activity, 13);
            assertEquals("camera-1", selector(activity).snapshot(org.robolectric.shadows.ShadowSystemClock.currentTimeMillis()).visible.get(0));
            assertEquals(13, config.visibleCount);
            invoke(activity, "showLayout"); AlertDialog dialog = ShadowAlertDialog.getLatestAlertDialog();
            CheckBox option = dialog.findViewById(R.id.layout_multi_motion); assertTrue(option.isChecked());
            option.setChecked(false); dialog.getButton(AlertDialog.BUTTON_POSITIVE).performClick(); shadowOf(Looper.getMainLooper()).idle();
            assertFalse(((AppConfig) field(MainActivity.class, "config").get(activity)).multiMotionLayout);
        } finally { controller.pause().stop().destroy(); }
    }
    @Test public void panoramicMotionUsesFullWidthAndFourBelowWithoutReplacingTheMainPlayer() throws Exception {
        ActivityController<MainActivity> controller = open(13, "AFTKM");
        try {
            MainActivity a = controller.get(); AppConfig c = (AppConfig) field(MainActivity.class, "config").get(a);
            for (int i=9;i<13;i++) { AppConfig.Camera cam=new AppConfig.Camera();cam.id="camera-"+i;cam.name=cam.id;cam.host="192.0.2.10";c.cameras.add(cam); }
            c.textureGrid=c.denseGrid=c.motionLayoutEight=true;
            field(MainActivity.class,"playbackLimits").set(a,PlaybackLimits.forDevice("AFTKM",false,true));
            invoke(a,"resetSelector");field(MainActivity.class,"setupOnly").set(a,false);field(MainActivity.class,"layoutFullscreen").set(a,true);
            long now=org.robolectric.shadows.ShadowSystemClock.currentTimeMillis();
            selector(a).activity("camera-12",now,now+100000);invoke(a,"render");assertFullLayout(a,8);
            CameraTile main=tiles(a).get("camera-12");
            Method report=CameraTile.class.getDeclaredMethod("reportAspect",int.class,int.class);report.setAccessible(true);
            report.invoke(main,1536,576);shadowOf(Looper.getMainLooper()).idle();invoke(a,"render");assertFullLayout(a,5);
            assertSame(main,tiles(a).get("camera-12"));assertEquals(1920,main.getWidth());assertEquals(720,main.getHeight());
            for(CameraTile tile:tiles(a).values())if(tile!=main){assertEquals(480,tile.getWidth());assertEquals(720,tile.getTop());assertEquals(360,tile.getHeight());assertTrue(tile.usesNativeGrid());}
            report.invoke(main,1920,1080);shadowOf(Looper.getMainLooper()).idle();invoke(a,"render");assertFullLayout(a,8);
        } finally {controller.pause().stop().destroy();}
    }
    @Test @org.robolectric.annotation.LooperMode(org.robolectric.annotation.LooperMode.Mode.PAUSED)
    public void shieldPairMetadataChangesGeometryWithoutReplacingActivePlayers() throws Exception {
        ActivityController<MainActivity> controller = open(13,"SHIELD Android TV");
        try {
            MainActivity a=controller.get(); AppConfig c=(AppConfig)field(MainActivity.class,"config").get(a);
            for(int i=9;i<13;i++){AppConfig.Camera cam=new AppConfig.Camera();cam.id="camera-"+i;cam.name=cam.id;cam.host="192.0.2.10";c.cameras.add(cam);}
            c.textureGrid=c.denseGrid=c.motionLayoutEight=c.multiMotionLayout=c.useMainStream=true;c.spotlightCamera="camera-1";
            field(MainActivity.class,"playbackLimits").set(a,PlaybackLimits.forDevice("SHIELD Android TV",false,true));
            invoke(a,"resetSelector");field(MainActivity.class,"setupOnly").set(a,false);field(MainActivity.class,"layoutFullscreen").set(a,true);
            long now=org.robolectric.shadows.ShadowSystemClock.currentTimeMillis();
            selector(a).activity("camera-12",now,now+100000);selector(a).activity("camera-11",now+1,now+100001);
            invoke(a,"render");assertFullLayout(a,10);
            java.util.List<String> active=new java.util.ArrayList<>(selector(a).snapshot(now+1).featured);
            CameraTile first=tiles(a).get(active.get(0)),second=tiles(a).get(active.get(1));
            Method report=CameraTile.class.getDeclaredMethod("reportAspect",int.class,int.class);report.setAccessible(true);
            report.invoke(first,1920,1080);report.invoke(second,1536,576);
            shadowOf(Looper.getMainLooper()).idle();invoke(a,"render");assertFullLayout(a,8);
            assertSame(first,tiles(a).get(active.get(0)));assertSame(second,tiles(a).get(active.get(1)));
            assertEquals(960,first.getWidth());assertEquals(540,first.getTop());assertEquals(1440,second.getWidth());assertEquals(0,second.getTop());
            assertFalse(first.usesNativeGrid());assertTrue(second.usesNativeGrid());
            report.invoke(first,4608,1728);shadowOf(Looper.getMainLooper()).idle();invoke(a,"render");assertFullLayout(a,6);
            assertSame(first,tiles(a).get(active.get(0)));assertSame(second,tiles(a).get(active.get(1)));
            assertEquals(1440,first.getWidth());assertEquals(540,first.getHeight());assertEquals(1440,second.getWidth());
            int starts=NoVideo.starts;
            report.invoke(first,4608,1728);shadowOf(Looper.getMainLooper()).idle();invoke(a,"render");assertEquals(starts,NoVideo.starts);
            ViewSelector.Selection pair = selector(a).snapshot(now + 1);
            assertNotNull(pair.extraPreview);
            @SuppressWarnings("unchecked")
            java.util.Map<String, Double> aspects =
                    (java.util.Map<String, Double>) field(MainActivity.class, "videoAspects").get(a);
            for (String id : pair.visible.subList(2, 6)) aspects.put(id, 16.0 / 9);
            aspects.put(pair.extraPreview, 16.0 / 9);
            report.invoke(first, 3840, 1080); report.invoke(second, 3840, 1080);
            shadowOf(Looper.getMainLooper()).idle(); measure(a); invoke(a, "render"); assertFullLayout(a, 7);
            assertSame(first, tiles(a).get(active.get(0))); assertSame(second, tiles(a).get(active.get(1)));
            CameraTile preview = tiles(a).get(pair.extraPreview);
            assertTrue(preview.usesNativeGrid());
            starts = NoVideo.starts;
            report.invoke(preview, 1920, 1080); shadowOf(Looper.getMainLooper()).idle(); measure(a); invoke(a, "render");
            assertSame(preview, tiles(a).get(pair.extraPreview)); assertEquals(starts, NoVideo.starts);
            report.invoke(first, 4608, 1728); report.invoke(second, 1536, 576);
            shadowOf(Looper.getMainLooper()).idle(); measure(a); invoke(a, "render"); assertFullLayout(a, 6);
            assertFalse(tiles(a).containsKey(pair.extraPreview));
            for(String id:active)selector(a).clearActivity(id,org.robolectric.shadows.ShadowSystemClock.currentTimeMillis());
            invoke(a,"render");assertFullLayout(a,6);
            org.robolectric.shadows.ShadowSystemClock.advanceBy(java.time.Duration.ofSeconds(15));
            invoke(a,"render");assertFullLayout(a,13);assertEquals(13,c.visibleCount);
        } finally {controller.pause().stop().destroy();}
    }
    @Test @org.robolectric.annotation.LooperMode(org.robolectric.annotation.LooperMode.Mode.PAUSED)
    public void doorbellMetadataResizesFocusWithoutReplacingMainAndRestoresOverview() throws Exception {
        ActivityController<MainActivity> controller = open(13, "SHIELD Android TV");
        try {
            MainActivity a = controller.get(); AppConfig c = (AppConfig) field(MainActivity.class, "config").get(a);
            for (int i = 9; i < 13; i++) {
                AppConfig.Camera cam = new AppConfig.Camera(); cam.id = "camera-" + i; cam.name = cam.id; cam.host = "192.0.2.10"; c.cameras.add(cam);
            }
            c.textureGrid = c.denseGrid = c.motionLayoutEight = c.multiMotionLayout = c.useMainStream = true;
            c.spotlightCamera = "camera-1";
            field(MainActivity.class, "playbackLimits").set(a, PlaybackLimits.forDevice("SHIELD Android TV", false, true));
            invoke(a, "resetSelector"); field(MainActivity.class, "setupOnly").set(a, false); field(MainActivity.class, "layoutFullscreen").set(a, true);
            long now = org.robolectric.shadows.ShadowSystemClock.currentTimeMillis();
            selector(a).activity("camera-12", now, now + 100000); invoke(a, "render"); assertFullLayout(a, 8);
            CameraTile main = tiles(a).get("camera-12");
            Method report = CameraTile.class.getDeclaredMethod("reportAspect", int.class, int.class); report.setAccessible(true);
            report.invoke(main, 2560, 1920); shadowOf(Looper.getMainLooper()).idle(); invoke(a, "render"); assertFullLayout(a, 11);
            assertSame(main, tiles(a).get("camera-12")); assertFalse(main.usesNativeGrid());
            assertEquals(1080, main.getWidth()); assertEquals(810, main.getHeight());
            int right = 0, bottom = 0;
            for (CameraTile tile : tiles(a).values()) if (tile != main) {
                assertTrue(tile.usesNativeGrid());
                if (tile.getTop() == 810) { bottom++; assertEquals(480, tile.getWidth()); }
                else { right++; assertTrue(tile.getLeft() >= 1080); assertEquals(420, tile.getWidth()); }
                assertEquals(270, tile.getHeight());
            }
            assertEquals(6, right); assertEquals(4, bottom);
            int starts = NoVideo.starts; report.invoke(main, 2560, 1920); shadowOf(Looper.getMainLooper()).idle();
            invoke(a, "render"); assertEquals(starts, NoVideo.starts);
            invoke(a, "resetSelector"); invoke(a, "render"); assertFullLayout(a, 11); assertSame(main, tiles(a).get("camera-12"));
            ((Runnable) field(CameraTile.class, "mainUnavailable").get(main)).run(); shadowOf(Looper.getMainLooper()).idle();
            invoke(a, "render"); assertFullLayout(a, 11); for (CameraTile tile : tiles(a).values()) assertTrue(tile.usesNativeGrid());
            selector(a).clearActivity("camera-12", org.robolectric.shadows.ShadowSystemClock.currentTimeMillis()); invoke(a, "render"); assertFullLayout(a, 11);
            org.robolectric.shadows.ShadowSystemClock.advanceBy(java.time.Duration.ofSeconds(15)); invoke(a, "render"); assertFullLayout(a, 13);
            assertEquals("camera-1", selector(a).snapshot(org.robolectric.shadows.ShadowSystemClock.currentTimeMillis()).visible.get(0)); assertEquals(13, c.visibleCount);
        } finally { controller.pause().stop().destroy(); }
    }
    @Test @org.robolectric.annotation.LooperMode(org.robolectric.annotation.LooperMode.Mode.PAUSED)
    public void fastMotionRetainsTheLiveTileAndRetiresTheOldMainBeforeStartingTheNewOne() throws Exception {
        ActivityController<MainActivity> controller = open(13, "SHIELD Android TV");
        try {
            MainActivity a = controller.get(); AppConfig c = (AppConfig) field(MainActivity.class, "config").get(a);
            for (int i = 9; i < 13; i++) { AppConfig.Camera cam = new AppConfig.Camera(); cam.id = "camera-" + i; cam.name = cam.id; cam.host = "192.0.2.10"; c.cameras.add(cam); }
            c.textureGrid = c.denseGrid = c.motionLayoutEight = c.multiMotionLayout = c.useMainStream = c.fastMotion = c.highResolutionCenter = true;
            c.spotlightCamera = "camera-1";
            field(MainActivity.class, "playbackLimits").set(a, PlaybackLimits.forDevice("SHIELD Android TV", false, true));
            invoke(a, "resetSelector"); field(MainActivity.class, "setupOnly").set(a, false); field(MainActivity.class, "layoutFullscreen").set(a, true);
            invoke(a, "render"); assertFullLayout(a, 13);
            CameraTile oldMain = tiles(a).get("camera-1"), warm = tiles(a).get("camera-12");
            androidx.media3.exoplayer.ExoPlayer oldMock = (androidx.media3.exoplayer.ExoPlayer) field(CameraTile.class, "player").get(warm);
            oldMock.release(); field(CameraTile.class, "player").set(warm, null);
            View nativeView = new View(a); warm.addView(nativeView, 0); int[] closes = {0};
            GridVideoSession live = new GridVideoSession() {
                public View view() { return nativeView; }
                public void start(String uri, Listener listener) { fail("Existing live grid must not reconnect"); }
                public Stats stats() { return new Stats(100, 100, 0, 1000, 640, 360); }
                public boolean supportsLivePreview() { return true; }
                public void close(Runnable complete) { closes[0]++; complete.run(); }
            };
            VideoProgress health = new VideoProgress(android.os.SystemClock.elapsedRealtime());
            health.frame(android.os.SystemClock.elapsedRealtime()); health.rendered(android.os.SystemClock.elapsedRealtime());
            field(CameraTile.class, "gridSession").set(warm, live); field(CameraTile.class, "progress").set(warm, health); field(CameraTile.class, "firstFrame").setBoolean(warm, true);
            NoVideo.beforeStart = tile -> {
                if (tile == warm) try { assertNull("Only one main decoder may be alive", field(CameraTile.class, "player").get(oldMain)); }
                catch (Exception e) { throw new AssertionError(e); }
            };
            long now = org.robolectric.shadows.ShadowSystemClock.currentTimeMillis(); selector(a).activity("camera-12", now, now + 100000);
            invoke(a, "render"); assertFullLayout(a, 8); assertSame(warm, tiles(a).get("camera-12"));
            assertSame(warm, nativeView.getParent()); assertEquals(0, closes[0]);
            assertSame(live, field(CameraTile.class, "previewSession").get(warm)); assertFalse(warm.usesNativeGrid());
            assertTrue("The prepared center keeps the strict hardware policy", hardwarePolicy(warm));
            assertNotNull(tileState(warm, "mainUnavailable"));
            int main = 0; for (CameraTile tile : tiles(a).values()) if (!tile.usesNativeGrid()) main++; assertEquals(1, main);
            assertTrue(tiles(a).size() + 1 <= 13); // The retained preview also counts toward the stream budget.
            selector(a).clearActivity("camera-12", org.robolectric.shadows.ShadowSystemClock.currentTimeMillis()); invoke(a, "render");
            org.robolectric.shadows.ShadowSystemClock.advanceBy(java.time.Duration.ofSeconds(15)); invoke(a, "render"); assertFullLayout(a, 13);
            assertEquals(1, closes[0]); assertNull(nativeView.getParent());
            invoke(a, "showLayout"); AlertDialog dialog = ShadowAlertDialog.getLatestAlertDialog();
            CheckBox fast = dialog.findViewById(R.id.layout_fast_motion); assertTrue(fast.isChecked()); fast.setChecked(false);
            dialog.getButton(AlertDialog.BUTTON_POSITIVE).performClick(); shadowOf(Looper.getMainLooper()).idle();
            assertFalse(((AppConfig) field(MainActivity.class, "config").get(a)).fastMotion);
        } finally { NoVideo.beforeStart = null; controller.pause().stop().destroy(); }
    }
    private void assertMotionGeometry(MainActivity activity, int slots) {
        CameraWall wall = activity.findViewById(R.id.camera_wall);
        long area = 0; int main = 0, large = 0;
        java.util.List<android.graphics.Rect> bounds = new java.util.ArrayList<>();
        for (int i = 0; i < wall.getChildCount(); i++) {
            CameraTile tile = (CameraTile) wall.getChildAt(i);
            android.graphics.Rect r = new android.graphics.Rect(tile.getLeft(), tile.getTop(), tile.getRight(), tile.getBottom());
            for (android.graphics.Rect previous : bounds) assertFalse(android.graphics.Rect.intersects(previous, r));
            bounds.add(r); area += (long) r.width() * r.height();
            if (r.width() == 960) { assertEquals(540, r.height()); large++; }
            else { assertEquals(480, r.width()); assertEquals(270, r.height()); }
            if (!tile.usesNativeGrid()) main++;
        }
        assertEquals(1920L * 1080, area); assertEquals(1, main); assertEquals(slots, large);
    }

    @Test @org.robolectric.annotation.LooperMode(org.robolectric.annotation.LooperMode.Mode.PAUSED)
    public void adaptiveMotionReleasesHiddenPlayersAndReturnsToTheThirteenCameraOverview() throws Exception {
        ActivityController<MainActivity> controller = open(13, "AFTKM");
        try {
            MainActivity activity = controller.get(); AppConfig config = (AppConfig) field(MainActivity.class, "config").get(activity);
            for (int i = 9; i < 13; i++) {
                AppConfig.Camera camera = new AppConfig.Camera(); camera.id = "camera-" + i;
                camera.name = "Camera " + i; camera.host = "192.0.2.10"; config.cameras.add(camera);
            }
            config.textureGrid = true; config.denseGrid = true; config.useMainStream = true;
            config.motionLayoutEight = true; config.spotlightCamera = "camera-1";
            field(MainActivity.class, "playbackLimits").set(activity, PlaybackLimits.forDevice("AFTKM", false, true));
            invoke(activity, "resetSelector"); field(MainActivity.class, "setupOnly").set(activity, false);
            field(MainActivity.class, "layoutFullscreen").set(activity, true); invoke(activity, "render"); assertFullLayout(activity, 13);
            Map<String, CameraTile> original = new java.util.HashMap<>(tiles(activity));
            NoVideo.beforeStart = tile -> {
                try {
                    for (String id : new String[]{"camera-7", "camera-8", "camera-9", "camera-10", "camera-11", "camera-12"})
                        assertNull("Hidden/replaced players must retire before main starts", field(CameraTile.class, "player").get(original.get(id)));
                } catch (Exception e) { throw new AssertionError(e); }
            };
            // App bytecode uses Robolectric's clock; the test runner's JDK System clock is real.
            long motionAt = org.robolectric.shadows.ShadowSystemClock.currentTimeMillis();
            selector(activity).activity("camera-12", motionAt, motionAt + 30000); invoke(activity, "render");
            NoVideo.beforeStart = null; assertFullLayout(activity, 8);
            CameraTile main = tiles(activity).get("camera-12"); assertFalse(main.usesNativeGrid());
            assertTrue(field(CameraTile.class, "mainStream").getBoolean(main)); assertEquals(1440, main.getWidth()); assertEquals(810, main.getHeight());
            long area = 0; java.util.List<android.graphics.Rect> bounds = new java.util.ArrayList<>();
            for (CameraTile tile : tiles(activity).values()) {
                android.graphics.Rect r = new android.graphics.Rect(tile.getLeft(), tile.getTop(), tile.getRight(), tile.getBottom());
                for (android.graphics.Rect previous : bounds) assertFalse(android.graphics.Rect.intersects(previous, r));
                bounds.add(r); area += (long) r.width() * r.height();
                if (tile != main) { assertEquals(480, tile.getWidth()); assertEquals(270, tile.getHeight()); assertTrue(tile.usesNativeGrid()); }
            }
            assertEquals(1920L * 1080, area); assertSame(original.get("camera-5"), tiles(activity).get("camera-5"));
            field(CameraTile.class, "mainFormatRejected").setBoolean(main, true);
            ((Runnable) field(CameraTile.class, "mainUnavailable").get(main)).run(); shadowOf(Looper.getMainLooper()).idle();
            assertFullLayout(activity, 8); for (CameraTile tile : tiles(activity).values()) assertTrue(tile.usesNativeGrid());
            assertTrue(field(CameraTile.class, "mainSuppressedFormatUnsupported").getBoolean(tiles(activity).get("camera-12")));
            long clearAt = org.robolectric.shadows.ShadowSystemClock.currentTimeMillis();
            selector(activity).clearActivity("camera-12", clearAt);
            assertEquals(8, selector(activity).snapshot(clearAt).visible.size());
            CameraTile held = tiles(activity).get("camera-12"); int starts = NoVideo.starts;
            invoke(activity, "render"); assertFullLayout(activity, 8);
            org.robolectric.shadows.ShadowSystemClock.advanceBy(java.time.Duration.ofSeconds(10));
            invoke(activity, "render"); assertFullLayout(activity, 8);
            assertSame(held, tiles(activity).get("camera-12")); assertEquals(starts, NoVideo.starts);
            org.robolectric.shadows.ShadowSystemClock.advanceBy(java.time.Duration.ofSeconds(5));
            invoke(activity, "render"); assertFullLayout(activity, 13);
            assertEquals("camera-1", selector(activity).snapshot(org.robolectric.shadows.ShadowSystemClock.currentTimeMillis()).visible.get(0));
            assertEquals(13, config.visibleCount); assertFalse(config.highResolutionCenter);
            invoke(activity, "showLayout"); AlertDialog dialog = ShadowAlertDialog.getLatestAlertDialog();
            CheckBox option = dialog.findViewById(R.id.layout_motion_eight); assertTrue(option.isChecked());
            option.setChecked(false); dialog.getButton(AlertDialog.BUTTON_POSITIVE).performClick(); shadowOf(Looper.getMainLooper()).idle();
            assertFalse(((AppConfig) field(MainActivity.class, "config").get(activity)).motionLayoutEight);
        } finally { NoVideo.beforeStart = null; controller.pause().stop().destroy(); }
    }
}
