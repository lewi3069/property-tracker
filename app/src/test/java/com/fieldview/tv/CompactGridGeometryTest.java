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
public class CompactGridGeometryTest {
    private static final double HD = 16.0 / 9;
    private static final double WIDE = 32.0 / 9;
    private static final double DUO = 8.0 / 3;
    private static final double DOORBELL = 4.0 / 3;

    @Test public void twoFourAndSixMixedFeedsUseMorePictureAreaInCameraOrder() {
        double[][] mixes = {{WIDE, HD}, {WIDE, DUO, HD, DOORBELL}, {WIDE, WIDE, DUO, HD, DOORBELL, HD}};
        for (int[] wallSize : new int[][]{{1280, 720}, {1920, 1080}, {3840, 2160}}) {
            int width = wallSize[0], height = wallSize[1];
            for (double[] aspects : mixes) {
                List<View> children = new ArrayList<>();
                CameraWall wall = wall(aspects.length, children);
                List<Rect> prior = frames(wall, width, height);
                wall.setCompactGridAspects(aspects);
                List<Rect> fitted = frames(wall, width, height);
                assertTrue(fittedArea(fitted, aspects) > fittedArea(prior, aspects) + .10 * width * height);
                for (int i = 0; i < children.size(); i++) assertSame(children.get(i), wall.getChildAt(i));
            }
        }
    }

    @Test public void standardAndUnknownAspectsKeepTheSameNineTileLayout() {
        CameraWall wall = wall(9, new ArrayList<>());
        List<Rect> baseline = frames(wall, 1921, 1081);
        double[] aspects = new double[9];
        Arrays.fill(aspects, HD);
        wall.setCompactGridAspects(aspects);
        assertEquals(baseline, frames(wall, 1921, 1081));
        aspects[0] = 0; aspects[3] = Double.NaN; aspects[8] = 99;
        wall.setCompactGridAspects(aspects);
        assertEquals(baseline, frames(wall, 1921, 1081));
    }

    private static CameraWall wall(int count, List<View> children) {
        CameraWall wall = new CameraWall(RuntimeEnvironment.getApplication());
        for (int i = 0; i < count; i++) {
            View child = new View(wall.getContext());
            wall.addView(child);
            children.add(child);
        }
        wall.setOrder(children);
        return wall;
    }

    private static List<Rect> frames(CameraWall wall, int width, int height) {
        wall.measure(View.MeasureSpec.makeMeasureSpec(width, View.MeasureSpec.EXACTLY),
                View.MeasureSpec.makeMeasureSpec(height, View.MeasureSpec.EXACTLY));
        wall.layout(0, 0, width, height);
        Rect viewport = new Rect(0, 0, width, height);
        List<Rect> frames = new ArrayList<>();
        for (int i = 0; i < wall.getChildCount(); i++) {
            View child = wall.getChildAt(i);
            Rect frame = new Rect(child.getLeft(), child.getTop(), child.getRight(), child.getBottom());
            assertFalse(frame.isEmpty());
            assertTrue(viewport.contains(frame));
            for (Rect previous : frames) assertFalse(Rect.intersects(previous, frame));
            if (i > 0) {
                Rect previous = frames.get(i - 1);
                assertTrue(frame.top > previous.top || (frame.top == previous.top && frame.left > previous.left));
            }
            frames.add(frame);
        }
        return frames;
    }

    private static double fittedArea(List<Rect> frames, double[] aspects) {
        double result = 0;
        for (int i = 0; i < frames.size(); i++) {
            Rect rect = frames.get(i);
            double height = Math.min(rect.height(), rect.width() / aspects[i]);
            result += aspects[i] * height * height;
        }
        return result;
    }
}
