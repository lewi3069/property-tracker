package com.fieldview.tv;

import org.junit.Test;
import org.junit.runner.RunWith;
import org.robolectric.RobolectricTestRunner;
import org.robolectric.annotation.Config;
import static org.junit.Assert.*;

@RunWith(RobolectricTestRunner.class)
@Config(sdk = 28)
public class CenterStreamBackoffTest {
    @Test public void unsupportedFormatReasonSurvivesMotionReturnsAndClearsWithTheFailure() {
        CenterStreamBackoff backoff = new CenterStreamBackoff(); AppConfig.Camera camera = new AppConfig.Camera();
        camera.id = "panorama"; camera.host = "192.0.2.10";
        backoff.failed(camera, 1000, true); assertTrue(backoff.formatUnsupported(camera, 2000));
        camera.mainPath = "/changed"; assertFalse(backoff.formatUnsupported(camera, 2001));
        backoff.failed(camera, 3000, true); assertFalse(backoff.formatUnsupported(camera, 3000 + CenterStreamBackoff.COOLDOWN_MS));
        backoff.failed(camera, 400000, true); backoff.clear(); assertFalse(backoff.formatUnsupported(camera, 400001));
        backoff.failed(camera, 500000); assertFalse(backoff.formatUnsupported(camera, 500001)); assertTrue(backoff.blocked(camera, 500001));
    }
    @Test public void cooldownIsPerCameraExpiresAndChangedSettingsCanRetry() {
        CenterStreamBackoff backoff = new CenterStreamBackoff();
        AppConfig.Camera first = new AppConfig.Camera(); first.id = "first"; first.host = "192.0.2.10";
        AppConfig.Camera other = new AppConfig.Camera(); other.id = "other"; other.host = "192.0.2.11";
        backoff.failed(first, 1000);
        assertTrue(backoff.blocked(first, 2000)); assertFalse(backoff.blocked(other, 2000));
        assertFalse(backoff.blocked(first, 1000 + CenterStreamBackoff.COOLDOWN_MS));
        backoff.failed(first, 400000); first.mainPath = "/new-main";
        assertFalse(backoff.blocked(first, 400001));
        backoff.failed(first, 400002); backoff.clear(); assertFalse(backoff.blocked(first, 400003));
    }
    @Test public void validTvQualityRelayIsTheTvMainAndKeysTheCooldownWhileTheGridStreamStaysDirect() {
        assertTrue(BuildConfig.TV_INTERFACE);
        // Fake relay data only: documentation addresses and an example login.
        String relay = "rtsp://viewer:example-relay%40only@192.0.2.30:8554/panorama?quality=tv";
        AppConfig.Camera camera = new AppConfig.Camera(); camera.id = "panorama"; camera.host = "192.0.2.10";
        String main = camera.streamUri(true), sub = camera.streamUri(false);
        // Missing or malformed saved values use the camera's own main.
        for (String ignored : new String[]{"", "   ", "rtsp://192.0.2.30:8554/panorama#tv", "http://192.0.2.30/panorama", "rtsp:///panorama"}) {
            camera.tvQualityUri = ignored; assertEquals(ignored, main, camera.streamUri(true)); assertEquals(sub, camera.streamUri(false));
        }
        camera.tvQualityUri = relay;
        assertEquals(relay, camera.streamUri(true)); assertEquals("The grid stream stays direct", sub, camera.streamUri(false));
        CenterStreamBackoff backoff = new CenterStreamBackoff();
        backoff.failed(camera, 1000, true); assertTrue(backoff.formatUnsupported(camera, 2000));
        camera.mainPath = "/changed"; assertTrue("The relay, not the unused main path, keys the cooldown", backoff.blocked(camera, 2001));
        camera.tvQualityUri = "rtsp://192.0.2.31:8554/panorama"; assertFalse("A changed relay can retry at once", backoff.blocked(camera, 2002));
        backoff.failed(camera, 3000); camera.tvQualityUri = ""; assertFalse("Clearing the relay retries the camera's own main", backoff.blocked(camera, 3001));
        backoff.failed(camera, 4000); camera.tvQualityUri = relay; assertFalse("Adding a relay retries at once", backoff.blocked(camera, 4001));
    }
}
