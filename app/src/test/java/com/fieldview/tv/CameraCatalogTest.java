package com.fieldview.tv;

import org.junit.Test;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.List;
import static org.junit.Assert.*;

public class CameraCatalogTest {
    @Test public void storedPhoneAutoCountIsIgnoredWithoutChangingCatalogIdentityOrGridSize() throws Exception {
        AppConfig config = new AppConfig(); config.cameras.add(camera("barn")); config.visibleCount = 9;
        assertFalse(config.toJson().has("phoneAutoCount"));
        for (Object stored : new Object[]{2, 3, 3.5, "3", true}) {
            org.json.JSONObject old = config.toJson().put("phoneAutoCount", stored);
            AppConfig restored = AppConfig.fromJson(old); org.json.JSONObject saved = restored.toJson();
            assertFalse(String.valueOf(stored), saved.has("phoneAutoCount"));
            assertEquals(9, restored.visibleCount); assertEquals(config.clientId, restored.clientId);
            assertEquals(config.cameras.get(0).toJson().toString(), restored.cameras.get(0).toJson().toString());
            assertEquals(config.toJson().toString(), saved.toString());
        }
    }
    @Test public void fasterMotionDefaultsOnAndCanRoundTripOffWithoutChangingCatalogOrIdentity() throws Exception {
        AppConfig c = new AppConfig(); c.cameras.add(camera("barn")); c.visibleCount = 13;
        org.json.JSONObject old = c.toJson(); old.remove("fastMotion"); assertTrue(AppConfig.fromJson(old).fastMotion);
        c.fastMotion = false; AppConfig restored = AppConfig.fromJson(c.toJson());
        assertFalse(restored.fastMotion); assertEquals(c.clientId, restored.clientId); assertEquals(13, restored.visibleCount);
        assertEquals(c.cameras.get(0).toJson().toString(), restored.cameras.get(0).toJson().toString());
    }
    @Test public void multiMotionIsOptInAndPreservesExistingSettingsOnRoundTrip() throws Exception {
        AppConfig config = new AppConfig(); config.cameras.add(camera("barn")); config.visibleCount = 13;
        config.motionLayoutEight = true; config.brokerUser = "test-viewer"; config.brokerPassword = "test-only";
        org.json.JSONObject old = config.toJson(); old.remove("multiMotionLayout"); assertFalse(AppConfig.fromJson(old).multiMotionLayout);
        config.multiMotionLayout = true; AppConfig restored = AppConfig.fromJson(config.toJson());
        assertTrue(restored.multiMotionLayout); assertTrue(restored.motionLayoutEight); assertEquals(13, restored.visibleCount);
        assertEquals(config.clientId, restored.clientId); assertEquals(config.brokerPassword, restored.brokerPassword);
        assertEquals(config.cameras.get(0).toJson().toString(), restored.cameras.get(0).toJson().toString());
    }
    @Test public void motionLayoutDefaultsOffAndRoundTripsWithoutChangingTheSavedCountOrIdentity() throws Exception {
        AppConfig config = new AppConfig(); config.cameras.add(camera("barn")); config.visibleCount = 13;
        org.json.JSONObject old = config.toJson(); old.remove("motionLayoutEight");
        assertFalse(AppConfig.fromJson(old).motionLayoutEight);
        config.motionLayoutEight = true; AppConfig restored = AppConfig.fromJson(config.toJson());
        assertTrue(restored.motionLayoutEight); assertEquals(13, restored.visibleCount);
        assertEquals(config.clientId, restored.clientId); assertEquals(config.cameras.get(0).toJson().toString(), restored.cameras.get(0).toJson().toString());
    }
    @Test public void highResolutionCenterIsOptInAndPreservesCatalogAndBrokerIdentity() throws Exception {
        AppConfig config = new AppConfig(); config.cameras.add(camera("barn"));
        org.json.JSONObject old = config.toJson(); old.remove("highResolutionCenter");
        assertFalse(AppConfig.fromJson(old).highResolutionCenter);
        config.highResolutionCenter = true;
        AppConfig restored = AppConfig.fromJson(config.toJson());
        assertTrue(restored.highResolutionCenter);
        assertEquals(config.clientId, restored.clientId);
        assertEquals(config.cameras.get(0).toJson().toString(), restored.cameras.get(0).toJson().toString());
    }
    @Test public void gridExperimentDefaultsOffForOldSettingsAndRoundTripsWithoutChangingCameras() throws Exception {
        AppConfig config = new AppConfig(); config.cameras.add(camera("barn"));
        org.json.JSONObject old = config.toJson(); old.remove("textureGrid");
        assertFalse(AppConfig.fromJson(old).textureGrid);
        config.textureGrid = true;
        AppConfig restored = AppConfig.fromJson(config.toJson());
        assertTrue(restored.textureGrid); assertEquals(config.cameras.get(0).password, restored.cameras.get(0).password);
    }
    @Test public void floatingCompatibilityPreferenceDefaultsOffAndSurvivesSavingAndCopying() throws Exception {
        AppConfig config = new AppConfig(); config.cameras.add(camera("barn"));
        assertFalse(config.softwareFloatingH264);
        org.json.JSONObject old = config.toJson(); old.remove("softwareFloatingH264");
        assertFalse(AppConfig.fromJson(old).softwareFloatingH264);
        config.softwareFloatingH264 = true;
        AppConfig copied = AppConfig.fromJson(config.toJson());
        assertTrue(copied.softwareFloatingH264);
        assertEquals(config.cameras.get(0).password, copied.cameras.get(0).password);
        assertEquals(config.visibleCount, copied.visibleCount);
    }

    @Test public void animalPriorityDefaultsOffAndRoundTripsWithoutChangingCatalogOrBrokerIdentity() throws Exception {
        AppConfig config = new AppConfig(); config.cameras.add(camera("barn"));
        config.brokerUser = "test-viewer"; config.brokerPassword = "test-only";
        assertFalse(config.animalPriority);
        org.json.JSONObject old = config.toJson(); old.remove("animalPriority"); assertFalse(AppConfig.fromJson(old).animalPriority);
        config.animalPriority = true; AppConfig restored = AppConfig.fromJson(config.toJson());
        assertTrue(restored.animalPriority); assertEquals(config.clientId, restored.clientId);
        assertEquals(config.brokerPassword, restored.brokerPassword); assertTrue(restored.fastMotion);
        assertEquals(config.cameras.get(0).toJson().toString(), restored.cameras.get(0).toJson().toString());
    }

    private AppConfig.Camera camera(String id) {
        AppConfig.Camera camera = new AppConfig.Camera();
        camera.id = id; camera.name = "Barn"; camera.zone = "pasture";
        camera.host = "192.0.2.20"; camera.port = 8554; camera.username = "viewer";
        camera.password = "example-only-secret"; camera.subPath = "/custom/sub?channel=2"; camera.mainPath = "/custom/main?channel=2";
        return camera;
    }
    @Test public void copyPrefillsAllConnectionFieldsWithoutSavingOrMutatingSource() {
        AppConfig config = new AppConfig(); AppConfig.Camera original = camera("barn"); config.cameras.add(original);
        AppConfig.Camera draft = config.copyCameraDraft(0);
        assertNotSame(original, draft); assertEquals(1, config.cameras.size());
        assertEquals("barn-copy", draft.id); assertEquals("Barn (copy)", draft.name);
        assertEquals(original.host, draft.host); assertEquals(original.port, draft.port);
        assertEquals(original.username, draft.username); assertEquals(original.password, draft.password);
        assertEquals(original.zone, draft.zone); assertEquals(original.subPath, draft.subPath); assertEquals(original.mainPath, draft.mainPath);
        draft.host = "192.0.2.21";
        assertEquals("192.0.2.20", original.host);
    }
    @Test public void copyUsesUniqueNamesAndIdsAndKeepsLongIdsValid() {
        AppConfig config = new AppConfig(); config.cameras.add(camera("barn")); config.cameras.add(config.copyCameraDraft(0));
        AppConfig.Camera second = config.copyCameraDraft(0);
        assertEquals("barn-copy-2", second.id); assertEquals("Barn (copy 2)", second.name);
        config.cameras.get(0).id = "abcdefghijklmnopqrstuvwxyzabcdefghijklmnopqrstuvwxyzabcdefgh";
        AppConfig.Camera longCopy = config.copyCameraDraft(0);
        assertTrue(longCopy.id.length() <= 60); assertTrue(longCopy.id.matches("[a-z0-9_-]{1,60}"));
    }
    @Test public void movingChangesDefaultOrderAndSurvivesSavingWithoutChangingCameras() throws Exception {
        AppConfig config = new AppConfig(); config.cameras.add(camera("barn")); config.cameras.add(camera("yard")); config.cameras.add(camera("gate"));
        assertTrue(config.moveCamera(2, 0));
        AppConfig restored = AppConfig.fromJson(config.toJson());
        assertEquals("gate", restored.cameras.get(0).id); assertEquals("barn", restored.cameras.get(1).id); assertEquals("yard", restored.cameras.get(2).id);
        List<String> ids = new ArrayList<>(); for (AppConfig.Camera camera : restored.cameras) ids.add(camera.id);
        assertEquals(Arrays.asList("gate", "barn"), new ViewSelector(ids, Collections.emptyMap(), 2).snapshot(0).visible);
        assertEquals("example-only-secret", restored.cameras.get(0).password);
        assertFalse(restored.moveCamera(0, -1)); assertFalse(restored.moveCamera(2, 3)); assertFalse(restored.moveCamera(1, 1));
        assertEquals("gate", restored.cameras.get(0).id);
    }

    @Test public void olderSavedCamerasRemainEnabledAfterUpgrade() throws Exception {
        AppConfig config = new AppConfig(); config.cameras.add(camera("barn"));
        org.json.JSONObject old = config.toJson();
        old.getJSONArray("cameras").getJSONObject(0).remove("enabled");
        AppConfig restored = AppConfig.fromJson(old);
        assertTrue(restored.cameras.get(0).enabled);
        assertEquals(1, restored.enabledCameras().size());
    }

    @Test public void disabledCamerasRetainSettingsAndOrderAcrossSaving() throws Exception {
        AppConfig config = new AppConfig();
        config.cameras.add(camera("barn")); config.cameras.add(camera("yard")); config.cameras.add(camera("gate"));
        config.cameras.get(0).enabled = false;
        AppConfig restored = AppConfig.fromJson(config.toJson());
        assertEquals(3, restored.cameras.size());
        assertFalse(restored.cameras.get(0).enabled);
        assertEquals("barn", restored.cameras.get(0).id);
        assertEquals("example-only-secret", restored.cameras.get(0).password);
        assertEquals("/custom/main?channel=2", restored.cameras.get(0).mainPath);
        assertEquals(Arrays.asList(restored.cameras.get(1), restored.cameras.get(2)), restored.enabledCameras());
        restored.cameras.get(0).enabled = true;
        assertEquals(restored.cameras, restored.enabledCameras());
    }

    // Fake relay data only: documentation addresses and an example login.
    private static final String RELAY = "rtsp://viewer:example-relay%40only@192.0.2.30:8554/barn?quality=tv";
    @Test public void tvQualityUrlIsOptionalForOlderSettingsAndRoundTripsWithItsCamera() throws Exception {
        AppConfig config = new AppConfig(); config.cameras.add(camera("barn")); config.cameras.add(camera("yard"));
        org.json.JSONObject legacy = config.toJson();
        assertFalse("Cameras without one keep their saved form", legacy.getJSONArray("cameras").getJSONObject(0).has("tvQualityUri"));
        AppConfig upgraded = AppConfig.fromJson(legacy);
        assertEquals("", upgraded.cameras.get(0).tvQualityUri); assertEquals(legacy.toString(), upgraded.toJson().toString());
        config.cameras.get(1).tvQualityUri = RELAY;
        AppConfig restored = AppConfig.fromJson(config.toJson());
        assertEquals("", restored.cameras.get(0).tvQualityUri); assertEquals(RELAY, restored.cameras.get(1).tvQualityUri);
        assertEquals("yard", restored.cameras.get(1).id); assertEquals("/custom/main?channel=2", restored.cameras.get(1).mainPath);
        assertEquals("/custom/sub?channel=2", restored.cameras.get(1).subPath); assertEquals("example-only-secret", restored.cameras.get(1).password);
        assertEquals(config.clientId, restored.clientId); assertEquals(config.toJson().toString(), restored.toJson().toString());
        // A damaged or hand-edited non-text value is ignored rather than played.
        for (Object stored : new Object[]{42, true, org.json.JSONObject.NULL, new org.json.JSONObject()}) {
            org.json.JSONObject damaged = config.toJson(); damaged.getJSONArray("cameras").getJSONObject(1).put("tvQualityUri", stored);
            assertEquals(String.valueOf(stored), "", AppConfig.fromJson(damaged).cameras.get(1).tvQualityUri);
        }
    }
    @Test public void copyLeavesTheTvQualityUrlEmptySoANewCameraCannotShowTheSourceRelay() {
        AppConfig config = new AppConfig(); AppConfig.Camera source = camera("barn"); source.tvQualityUri = RELAY; config.cameras.add(source);
        AppConfig.Camera draft = config.copyCameraDraft(0);
        assertEquals("", draft.tvQualityUri); assertEquals(RELAY, source.tvQualityUri);
        assertEquals(source.mainPath, draft.mainPath); assertEquals(source.subPath, draft.subPath); assertEquals(source.host, draft.host);
    }
    @Test public void tvQualityUrlAcceptsRtspHostsWithEncodedLoginOrQueryAndRejectsOtherForms() {
        for (String valid : new String[]{
                "rtsp://192.0.2.30:8554/barn", "rtsp://192.0.2.30/barn", "rtsp://192.0.2.30:65535",
                "rtsp://relay.example.invalid:8554/barn?quality=tv&channel=1", RELAY,
                "rtsp://viewer:example%3Aonly%23secret@192.0.2.30:8554/barn", "rtsp://[2001:db8::30]:8554/barn"})
            assertTrue(valid, AppConfig.Camera.validTvQualityUri(valid));
        for (String invalid : new String[]{
                null, "", " ", "/barn", "192.0.2.30:8554/barn", "http://192.0.2.30:8554/barn", "rtsps://192.0.2.30:8554/barn",
                "RTSP://192.0.2.30/barn", "rtsp:barn", "rtsp:///barn", "rtsp://:8554/barn", "rtsp://viewer:example@:8554/barn",
                "rtsp://192.0.2.30:/barn", "rtsp://192.0.2.30:0/barn", "rtsp://192.0.2.30:65536/barn", "rtsp://192.0.2.30:99999999999/barn",
                "rtsp://192.0.2.30:+8554/barn", "rtsp://192.0.2.30:08554/barn", "rtsp://192.0.2.30:port/barn",
                "rtsp://192.0.2.30:8554/barn#tv", "rtsp://192.0.2.30:8554/barn#", "rtsp://viewer:example@only@192.0.2.30/barn",
                "rtsp://192.0.2.30/ba rn", " rtsp://192.0.2.30/barn", "rtsp://192.0.2.30/barn\n", "rtsp://192.0.2.30/%zz", "rtsp://bad_host/barn"})
            assertFalse(String.valueOf(invalid), AppConfig.Camera.validTvQualityUri(invalid));
    }

    @Test public void copyingDisabledCameraKeepsItDisabledWithoutChangingSource() {
        AppConfig config = new AppConfig(); config.cameras.add(camera("barn"));
        config.cameras.get(0).enabled = false;
        AppConfig.Camera draft = config.copyCameraDraft(0);
        assertFalse(draft.enabled);
        draft.enabled = true;
        assertFalse(config.cameras.get(0).enabled);
        assertTrue(config.enabledCameras().isEmpty());
    }
}
