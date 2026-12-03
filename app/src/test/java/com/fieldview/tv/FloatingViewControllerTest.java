package com.fieldview.tv;

import java.util.Arrays;
import org.junit.Test;
import static org.junit.Assert.*;

public class FloatingViewControllerTest {
    private FloatingViewController controller() { return new FloatingViewController(Arrays.asList("default", "yard", "barn"), "default"); }

    @Test public void motionEndsBackAtSelectedDefault() {
        FloatingViewController c = controller();
        assertEquals("default", c.camera(0));
        assertTrue(c.activity("yard", true, 1000, 31000));
        assertEquals("yard", c.camera(1000));
        assertTrue(c.activity("yard", false, 2000, 32000));
        assertEquals("default", c.camera(2000));
    }

    @Test public void missingOffMessageExpiresSafely() {
        FloatingViewController c = controller(); c.activity("yard", true, 0, 30000);
        assertEquals("yard", c.camera(29999)); assertEquals("default", c.camera(30000));
    }

    @Test public void heartbeatsHoldCurrentCameraAndExtendItsDeadline() {
        FloatingViewController c = controller(); c.activity("yard", true, 0, 30000);
        assertEquals("yard", c.camera(0));
        c.activity("barn", true, 1000, 31000); c.activity("yard", true, 10000, 40000);
        assertEquals("yard", c.camera(30001));
        assertEquals("default", c.camera(40000));
    }

    @Test public void anotherActiveCameraContinuesUntilAllMotionEnds() {
        FloatingViewController c = controller(); c.activity("yard", true, 0, 30000);
        assertEquals("yard", c.camera(0)); c.activity("barn", true, 1000, 31000);
        assertEquals("yard", c.camera(1000)); c.activity("yard", false, 2000, 32000);
        assertEquals("barn", c.camera(2000)); c.activity("barn", false, 3000, 33000);
        assertEquals("default", c.camera(3000));
    }

    @Test public void defaultMotionDoesNotHideOtherCameraActivity() {
        FloatingViewController c = controller(); c.activity("default", true, 0, 30000);
        c.activity("yard", true, 1000, 31000); assertEquals("yard", c.camera(1000));
        c.activity("yard", false, 2000, 32000); assertEquals("default", c.camera(2000));
    }

    @Test public void animalInterruptsAnEarlierOrdinaryOverrideAndItsDowngradeKeepsTheCurrentCamera() {
        FloatingViewController c = controller(); c.setAnimalPriority(true);
        c.activity("yard", true, 0, 30000); assertEquals("yard", c.camera(0));
        c.activity("barn", true, 1000, 31000, true, false); assertEquals("barn", c.camera(1000));
        c.activity("barn", true, 2000, 32000); assertEquals("barn", c.camera(2000)); // Animal over; motion continues.
        c.activity("barn", false, 3000, 33000); assertEquals("yard", c.camera(3000));
        assertEquals("default", c.camera(30000));
    }

    @Test public void equalRankAnimalsWaitAndAnAnimalOnTheDefaultOutranksOrdinaryActivity() {
        FloatingViewController c = controller(); c.setAnimalPriority(true);
        c.activity("yard", true, 0, 30000, true, false); assertEquals("yard", c.camera(0));
        c.activity("barn", true, 1000, 31000, true, false); assertEquals("yard", c.camera(1000));
        c.activity("yard", false, 2000, 32000); assertEquals("barn", c.camera(2000));
        c.activity("barn", true, 3000, 33000);
        c.activity("default", true, 4000, 34000, true, false); assertEquals("default", c.camera(4000));
        c.activity("default", true, 5000, 35000); assertEquals("barn", c.camera(5000));
    }

    @Test public void homeAssistantOptInLastsOnlyWhileItsActivityIsFreshAndIgnoresDisabledCameras() {
        FloatingViewController c = controller();
        assertFalse(c.activity("disabled", true, 0, 30000, true, true));
        c.activity("yard", true, 0, 60000); assertEquals("yard", c.camera(0));
        c.activity("barn", true, 1000, 31000, true, false); assertEquals("yard", c.camera(1000)); // No opt-in yet.
        c.activity("barn", true, 2000, 11000, true, true); assertEquals("barn", c.camera(2000));
        assertEquals("yard", c.camera(11000));
    }

    @Test public void explicitSelectionBecomesTheNewSessionDefault() {
        FloatingViewController c = controller(); c.activity("yard", true, 0, 30000); c.camera(0);
        assertTrue(c.selectDefault("barn")); assertEquals("barn", c.camera(1000));
        c.activity("yard", true, 2000, 32000); assertEquals("yard", c.camera(2000));
        assertEquals("barn", c.camera(32000));
        assertFalse(c.selectDefault("disabled")); assertFalse(c.activity("disabled", true, 0, 1000));
        assertFalse(c.activity("yard", true, 1000, 1000)); assertFalse(c.activity("yard", true, 1000, 999999));
    }
}
