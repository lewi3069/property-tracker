package com.fieldview.tv;

import android.graphics.Rect;
import android.view.View;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import org.junit.Test;
import org.junit.runner.RunWith;
import org.robolectric.RobolectricTestRunner;
import org.robolectric.RuntimeEnvironment;
import org.robolectric.annotation.Config;
import static org.junit.Assert.*;

@RunWith(RobolectricTestRunner.class)
@Config(sdk = 28)
public class OverviewGeometryTest {
    private static final double HD = 16.0 / 9;
    private static final double DUO = 8.0 / 3;
    private static final int[][] WALLS = {{1280, 720}, {1920, 1080}, {3840, 2160}, {1901, 1049}};

    @Test public void mixedOverviewUsesMoreScreenAndKeepsCenterAndTileOrder() {
        double[] aspects = {4.0 / 3, HD, HD, HD, DUO, DUO, HD, HD, DUO, HD, HD, HD, 32.0 / 9};
        for (int[] size : WALLS) {
            int width = size[0], height = size[1];
            CameraWall wall = createWall();
            List<View> children = new ArrayList<>();
            for (int i = 0; i < 13; i++) children.add(wall.getChildAt(i));
            List<Rect> before = layout(wall, width, height);
            wall.setOverviewAspects(aspects);
            List<Rect> after = layout(wall, width, height);
            double areaBefore = 0, areaAfter = 0;
            for (int i = 0; i < 13; i++) {
                areaBefore += fittedArea(before.get(i), aspects[i]);
                areaAfter += fittedArea(after.get(i), aspects[i]);
                assertSame(children.get(i), wall.getChildAt(i));
            }
            assertTrue(areaAfter > areaBefore + .08 * width * height);
            assertTrue(after.get(0).contains(width / 2, height / 2));
            assertTrue(fittedArea(after.get(0), aspects[0]) >= fittedArea(before.get(0), aspects[0]));
            // The positions either side of the center still follow the original remote navigation order.
            assertEquals(after.get(1).right, after.get(0).left);
            assertEquals(after.get(4).left, after.get(0).right);
            assertEquals(after.get(2).bottom, after.get(0).top);
            assertEquals(after.get(10).top, after.get(0).bottom);
        }
    }

    @Test public void ordinaryAndUnknownMetadataKeepAbuttingDefaultCells() {
        CameraWall wall = createWall();
        List<Rect> before = layout(wall, 1920, 1080);
        assertEquals(new Rect(480, 270, 1440, 810), before.get(0));
        assertEquals(new Rect(0, 0, 480, 270), before.get(1));
        double[] aspects = new double[13];
        Arrays.fill(aspects, HD);
        wall.setOverviewAspects(aspects);
        assertEquals(before, layout(wall, 1920, 1080));
        aspects[0] = 0; aspects[4] = Double.NaN; aspects[8] = Double.POSITIVE_INFINITY; aspects[12] = 50;
        wall.setOverviewAspects(aspects);
        assertEquals(before, layout(wall, 1920, 1080));
    }

    private static CameraWall createWall() {
        CameraWall wall = new CameraWall(RuntimeEnvironment.getApplication());
        List<View> children = new ArrayList<>();
        for (int i = 0; i < 13; i++) {
            View tile = new View(wall.getContext());
            wall.addView(tile);
            children.add(tile);
        }
        wall.setOrder(children);
        return wall;
    }

    private static List<Rect> layout(CameraWall wall, int width, int height) {
        wall.measure(View.MeasureSpec.makeMeasureSpec(width, View.MeasureSpec.EXACTLY),
                View.MeasureSpec.makeMeasureSpec(height, View.MeasureSpec.EXACTLY));
        wall.layout(0, 0, width, height);
        Rect viewport = new Rect(0, 0, width, height);
        List<Rect> frames = new ArrayList<>();
        long allocated = 0;
        for (int i = 0; i < 13; i++) {
            View tile = wall.getChildAt(i);
            Rect frame = new Rect(tile.getLeft(), tile.getTop(), tile.getRight(), tile.getBottom());
            assertFalse(frame.isEmpty());
            assertTrue(viewport.contains(frame));
            for (Rect previous : frames) assertFalse(Rect.intersects(previous, frame));
            frames.add(frame);
            allocated += (long) frame.width() * frame.height();
        }
        assertEquals((long) width * height, allocated);
        return frames;
    }

    private static double fittedArea(Rect frame, double aspect) {
        double height = Math.min(frame.height(), frame.width() / aspect);
        return aspect * height * height;
    }
}
