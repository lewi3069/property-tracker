package com.fieldview.tv;

import android.app.Activity;
import android.graphics.Rect;
import android.view.View;
import java.util.ArrayList;
import java.util.List;
import org.junit.After;
import org.junit.Test;
import org.junit.runner.RunWith;
import org.robolectric.Robolectric;
import org.robolectric.RobolectricTestRunner;
import org.robolectric.android.controller.ActivityController;
import org.robolectric.annotation.Config;
import static org.junit.Assert.*;

@RunWith(RobolectricTestRunner.class)
@Config(sdk = 28)
public class PanoramicPairGeometryTest {
    /** Measured 720p, 1080p and 4K TV walls. */
    private static final int[][] WALLS = {{1280, 720}, {1920, 1080}, {3840, 2160}};
    /** 32:9 as measured from 720p, 1080p and 4K panoramic streams, plus an aligned-height report. */
    private static final double[] ULTRA_WIDE = {2560.0 / 720, 3840.0 / 1080, 7680.0 / 2160, 3840.0 / 1088};
    private static final double DUO = 4608.0 / 1728;
    private ActivityController<Activity> controller;
    @After public void close() { if (controller != null) controller.pause().stop().destroy(); }

    private List<Rect> layout(int count, double first, double second) { return layout(1920, 1080, count, first, second); }
    private List<Rect> layout(int width, int height, int count, double first, double second) {
        return layout(width, height, count, first, second, DualPanoramaLayout.DEFAULT, 0);
    }
    private List<Rect> layout(int width, int height, int count, double first, double second, int arrangement, double third) {
        if (controller == null) controller = Robolectric.buildActivity(Activity.class).setup();
        CameraWall wall = new CameraWall(controller.get()); wall.setFullscreen(true);
        wall.setMotionLayoutSlots(2); wall.setFeaturedCount(2); wall.setActiveAspects(first, second);
        wall.setDualPanoramaArrangement(arrangement, third);
        List<View> children = new ArrayList<>();
        for (int i = 0; i < count; i++) { View v = new View(controller.get()); children.add(v); wall.addView(v); }
        wall.setOrder(children);
        wall.measure(View.MeasureSpec.makeMeasureSpec(width, View.MeasureSpec.EXACTLY), View.MeasureSpec.makeMeasureSpec(height, View.MeasureSpec.EXACTLY));
        wall.layout(0, 0, width, height);
        List<Rect> result = new ArrayList<>(); long area = 0;
        for (View v : children) {
            Rect r = new Rect(v.getLeft(), v.getTop(), v.getRight(), v.getBottom());
            assertTrue(r.width() > 0 && r.height() > 0); assertTrue(r.left >= 0 && r.top >= 0 && r.right <= width && r.bottom <= height);
            for (Rect previous : result) assertFalse(Rect.intersects(previous, r));
            area += (long) r.width() * r.height(); result.add(r);
        }
        assertEquals((long) width * height, area); return result;
    }
    /** The picture fills the tile within pixel rounding: no crop, stretch or visible padding. */
    private static void assertFits(double aspect, Rect r) {
        assertEquals("tile " + r.toShortString() + " for " + aspect, aspect * r.height(), r.width(), aspect + 1);
    }
    /** A thumbnail keeps at least an eighth of the wall in each direction. */
    private static void assertUseful(Rect r, int width, int height) {
        assertTrue("thumbnail " + r.toShortString(), r.width() >= width / 8 && r.height() >= height / 8);
    }

    @Test public void twoDuosStackWithFourSixteenByNineThumbnails() {
        List<Rect> r = layout(6, 8.0/3, 8.0/3);
        assertEquals(new Rect(0,0,1440,540),r.get(0)); assertEquals(new Rect(0,540,1440,1080),r.get(1));
        for (int i=2;i<6;i++) { assertEquals(480,r.get(i).width()); assertEquals(270,r.get(i).height()); }
    }
    @Test public void mixedPairFitsBothActiveImagesAndSixThumbnailsInEitherFeaturedOrder() {
        for (boolean wideFirst : new boolean[]{true,false}) {
            List<Rect> r = layout(8,wideFirst?8.0/3:16.0/9,wideFirst?16.0/9:8.0/3);
            assertEquals(new Rect(0,0,1440,540),r.get(wideFirst?0:1));
            assertEquals(new Rect(0,540,960,1080),r.get(wideFirst?1:0));
            for (int i=2;i<8;i++) { assertEquals(480,r.get(i).width()); assertEquals(270,r.get(i).height()); }
        }
    }
    @Test public void unequalPanoramasUseTheirMeasuredRatiosAndBadMetadataRemainsBounded() {
        List<Rect> r = layout(6,2.5,3);
        assertEquals(2.5,(double)r.get(0).width()/r.get(0).height(),.01);
        assertEquals(3,(double)r.get(1).width()/r.get(1).height(),.01);
        layout(8,8.0/3,Double.NaN);
        layout(10,Double.POSITIVE_INFINITY,0);
    }
    @Test public void ordinaryDuoAndRegularGeometryScalesUnchangedAcrossTvSizes() {
        for (int[] wall : WALLS) {
            int w = wall[0], h = wall[1];
            List<Rect> pair = layout(w, h, 6, DUO, DUO);
            assertEquals(new Rect(0, 0, w * 3 / 4, h / 2), pair.get(0)); assertEquals(new Rect(0, h / 2, w * 3 / 4, h), pair.get(1));
            for (int i = 2; i < 6; i++) assertEquals(new Rect(w * 3 / 4, h * (i - 2) / 4, w, h * (i - 1) / 4), pair.get(i));
            for (boolean wideFirst : new boolean[]{true, false}) {
                List<Rect> r = layout(w, h, 8, wideFirst ? DUO : 16.0 / 9, wideFirst ? 16.0 / 9 : DUO);
                assertEquals(new Rect(0, 0, w * 3 / 4, h / 2), r.get(wideFirst ? 0 : 1));
                assertEquals(new Rect(0, h / 2, w / 2, h), r.get(wideFirst ? 1 : 0));
                for (int i = 2; i < 8; i++) { assertEquals(w / 4, r.get(i).width()); assertEquals(h / 4, r.get(i).height()); }
            }
        }
    }
    @Test public void ultraWideAndRegularFitBothPicturesWithSixThumbnailsInEitherFeaturedOrder() {
        for (int[] wall : WALLS) for (double wide : ULTRA_WIDE) for (double regular : new double[]{16.0 / 9, 4.0 / 3})
            for (boolean wideFirst : new boolean[]{true, false}) {
                int w = wall[0], h = wall[1];
                List<Rect> r = layout(w, h, 8, wideFirst ? wide : regular, wideFirst ? regular : wide);
                Rect panorama = r.get(wideFirst ? 0 : 1), other = r.get(wideFirst ? 1 : 0);
                assertFits(wide, panorama); assertFits(regular, other);
                assertEquals(0, panorama.left); assertEquals(0, panorama.top); assertTrue(panorama.right <= w * .85 + 1);
                assertEquals(0, other.left); assertEquals(panorama.bottom, other.top); assertEquals(h, other.bottom);
                for (int i = 2; i < 8; i++) assertUseful(r.get(i), w, h);
                for (int i = 2; i < 4; i++) { assertEquals(panorama.right, r.get(i).left); assertTrue(r.get(i).bottom <= panorama.bottom); }
                for (int i = 4; i < 8; i++) { assertTrue(r.get(i).left >= other.right); assertTrue(r.get(i).top >= other.top); }
            }
        // At 1080p the panorama's 1632x459 picture previously sat in a 1632x540 tile; the regular view now takes the reclaimed rows.
        List<Rect> r = layout(8, 32.0 / 9, 16.0 / 9);
        assertEquals(new Rect(0, 0, 1632, 459), r.get(0)); assertEquals(new Rect(0, 459, 1104, 1080), r.get(1));
        assertEquals(new Rect(1632, 0, 1920, 229), r.get(2)); assertEquals(new Rect(1632, 229, 1920, 459), r.get(3));
    }
    @Test public void ultraWideWithDuoKeepsTheSidebarAndFitsBothPicturesInEitherFeaturedOrder() {
        for (int[] wall : WALLS) for (double wide : ULTRA_WIDE) for (boolean wideFirst : new boolean[]{true, false}) {
            int w = wall[0], h = wall[1];
            double first = wideFirst ? wide : DUO, second = wideFirst ? DUO : wide;
            List<Rect> r = layout(w, h, 6, first, second);
            assertFits(first, r.get(0)); assertFits(second, r.get(1));
            assertEquals(new Rect(0, 0, r.get(0).right, r.get(0).bottom), r.get(0));
            assertEquals(new Rect(0, r.get(0).bottom, r.get(0).right, h), r.get(1));
            for (int i = 2; i < 6; i++) { assertEquals(r.get(0).right, r.get(i).left); assertEquals(w, r.get(i).right); assertUseful(r.get(i), w, h); }
        }
    }
    @Test public void twoUltraWidePanoramasFitAboveWithThumbnailsBesideAndBelowInEitherOrder() {
        for (int[] wall : WALLS) for (double first : ULTRA_WIDE) for (double second : new double[]{32.0 / 9, 3840.0 / 1088}) {
            int w = wall[0], h = wall[1];
            List<Rect> r = layout(w, h, 6, first, second);
            assertFits(first, r.get(0)); assertFits(second, r.get(1));
            assertEquals(new Rect(0, 0, r.get(0).right, r.get(0).bottom), r.get(0));
            assertEquals(new Rect(0, r.get(0).bottom, r.get(0).right, r.get(1).bottom), r.get(1));
            assertTrue(r.get(1).bottom < h);
            for (int i = 2; i < 6; i++) assertUseful(r.get(i), w, h);
            for (int i = 2; i < 4; i++) { assertEquals(r.get(0).right, r.get(i).left); assertTrue(r.get(i).bottom <= r.get(1).bottom); }
            for (int i = 4; i < 6; i++) assertEquals(r.get(1).bottom, r.get(i).top);
        }
        List<Rect> r = layout(6, 32.0 / 9, 32.0 / 9);
        assertEquals(new Rect(0, 0, 1440, 405), r.get(0)); assertEquals(new Rect(0, 405, 1440, 810), r.get(1));
        assertEquals(new Rect(1440, 0, 1920, 405), r.get(2)); assertEquals(new Rect(1440, 405, 1920, 810), r.get(3));
        assertEquals(new Rect(0, 810, 960, 1080), r.get(4)); assertEquals(new Rect(960, 810, 1920, 1080), r.get(5));
    }
    @Test public void unusualPanoramaDimensionsAndWallsStayBoundedWithoutOverlap() {
        int[][] walls = {{1280, 720}, {1920, 1080}, {1440, 1080}, {2560, 1080}, {1080, 1920}};
        double[][] pairs = {{99, 99}, {2.21, 99}, {99, 2.21}, {6, 6}, {12, 12}, {32.0 / 9, 32.0 / 9}, {DUO, 32.0 / 9}};
        double[][] mixed = {{99, 16.0 / 9}, {16.0 / 9, 99}, {99, 2.2}, {32.0 / 9, .01}, {32.0 / 9, Double.NaN}, {Double.POSITIVE_INFINITY, 32.0 / 9}};
        for (int[] wall : walls) {
            for (double[] pair : pairs) layout(wall[0], wall[1], 6, pair[0], pair[1]);
            for (double[] pair : mixed) layout(wall[0], wall[1], 8, pair[0], pair[1]);
        }
    }

    @Test public void thirdPanoramaFillsTheWallWithSixFeeds() {
        double hd = 16.0 / 9, wide = 32.0 / 9;
        for (int[] size : WALLS) {
            int w = size[0], h = size[1];
            double[] aspects = {wide, wide, hd, hd, wide, hd, hd};
            int arrangement = DualPanoramaLayout.choose(w, h, aspects);
            assertEquals(4, arrangement);
            List<Rect> frames = layout(w, h, 6, wide, wide, arrangement, wide);
            assertEquals(frames.get(1).bottom, frames.get(4).top);
            for (int i = 0; i < frames.size(); i++) assertFits(aspects[i], frames.get(i));
        }
    }

    @Test public void oneExtraPreviewFillsMoreOfAnUltraWidePairAndKeepsTheirSizes() {
        double hd = 16.0 / 9, wide = 32.0 / 9;
        double[] aspects = {wide, wide, hd, hd, hd, hd, hd};
        for (int[] size : WALLS) {
            int w = size[0], h = size[1];
            List<Rect> baseline = layout(w, h, 6, wide, wide);
            int arrangement = DualPanoramaLayout.choose(w, h, aspects);
            assertEquals(DualPanoramaLayout.EXTRA_PREVIEW, arrangement);
            List<Rect> improved = layout(w, h, 7, wide, wide, arrangement, 0);
            assertEquals(baseline.subList(0, 2), improved.subList(0, 2));
            assertTrue(fittedArea(improved, aspects) > fittedArea(baseline, aspects) + .05 * w * h);
        }
        assertEquals(DualPanoramaLayout.DEFAULT, DualPanoramaLayout.choose(1920, 1080,
                new double[]{DUO, DUO, hd, hd, hd, hd, hd}));
        assertEquals(DualPanoramaLayout.DEFAULT, DualPanoramaLayout.choose(1920, 1080,
                new double[]{wide, wide, hd, hd, hd, hd, 0}));
    }

    private static double fittedArea(List<Rect> frames, double[] aspects) {
        double area = 0;
        for (int i = 0; i < frames.size(); i++) {
            Rect r = frames.get(i);
            double height = Math.min(r.height(), r.width() / aspects[i]);
            area += height * height * aspects[i];
        }
        return area;
    }
}
