package com.fieldview.tv;

import android.graphics.Rect;
import android.view.View;
import java.util.ArrayList;
import java.util.List;
import org.junit.Test;
import org.junit.runner.RunWith;
import org.robolectric.RobolectricTestRunner;
import org.robolectric.RuntimeEnvironment;
import org.robolectric.annotation.Config;
import static org.junit.Assert.*;

@RunWith(RobolectricTestRunner.class)
@Config(sdk = 28)
public class SevenCameraGeometryTest {
    private static final double HD = 16.0 / 9;
    private static final double PANORAMA = 32.0 / 9;
    private static final double DUO = 8.0 / 3;
    private static final int[][] WALLS = {{1280, 720}, {1920, 1080}, {3840, 2160}};

    @Test public void mixedPicturesUseMoreOfTheWallWithoutReplacingOrReorderingViews() {
        for (int[] size : WALLS) {
            int width = size[0], height = size[1];
            CameraWall wall = createWall();
            List<View> children = new ArrayList<>();
            for (int i = 0; i < 7; i++) children.add(wall.getChildAt(i));
            List<Rect> baseline = layout(wall, width, height);
            for (int panoramicIndex = 0; panoramicIndex < 3; panoramicIndex++) {
                double[] aspects = {HD, HD, HD, HD, 4.0 / 3, HD, HD};
                aspects[panoramicIndex] = PANORAMA;
                aspects[(panoramicIndex + 1) % 3] = DUO;
                wall.setSevenCameraAspects(aspects);
                List<Rect> updated = layout(wall, width, height);

                double wallArea = (double) width * height;
                assertTrue(fittedArea(updated, aspects) - fittedArea(baseline, aspects) > .07 * wallArea);
                Rect panorama = updated.get(panoramicIndex);
                assertEquals(0, panorama.top);
                assertEquals(width, panorama.width());
                for (int i = 0; i < 7; i++) assertSame(children.get(i), wall.getChildAt(i));
            }
        }
    }

    @Test public void standardAndInvalidMetadataKeepTheDefaultMosaic() {
        for (int[] size : new int[][]{{1920, 1080}, {1351, 713}}) {
            int w = size[0], h = size[1];
            CameraWall wall = createWall();
            List<Rect> baseline = layout(wall, w, h);
            assertEquals(new Rect(0, 0, w / 2, h / 2), baseline.get(0));
            assertEquals(new Rect(w / 2, 0, w, h / 2), baseline.get(1));
            assertEquals(new Rect(0, h / 2, w / 2, h), baseline.get(2));
            wall.setSevenCameraAspects(new double[]{HD, 0, Double.NaN, Double.POSITIVE_INFINITY, .05, 20, HD});
            assertEquals(baseline, layout(wall, w, h));
        }
    }

    private static CameraWall createWall() {
        CameraWall wall = new CameraWall(RuntimeEnvironment.getApplication());
        wall.setFullscreen(true);
        wall.setMotionLayoutSlots(3);
        wall.setFeaturedCount(3);
        List<View> children = new ArrayList<>();
        for (int i = 0; i < 7; i++) {
            View child = new View(wall.getContext());
            wall.addView(child);
            children.add(child);
        }
        wall.setOrder(children);
        return wall;
    }

    private static List<Rect> layout(CameraWall wall, int width, int height) {
        wall.measure(View.MeasureSpec.makeMeasureSpec(width, View.MeasureSpec.EXACTLY),
                View.MeasureSpec.makeMeasureSpec(height, View.MeasureSpec.EXACTLY));
        wall.layout(0, 0, width, height);
        List<Rect> result = new ArrayList<>();
        Rect viewport = new Rect(0, 0, width, height);
        long area = 0;
        for (int i = 0; i < 7; i++) {
            View child = wall.getChildAt(i);
            Rect frame = new Rect(child.getLeft(), child.getTop(), child.getRight(), child.getBottom());
            assertFalse(frame.isEmpty());
            assertTrue(viewport.contains(frame));
            for (Rect previous : result) assertFalse(Rect.intersects(previous, frame));
            result.add(frame);
            area += (long) frame.width() * frame.height();
        }
        assertEquals((long) width * height, area);
        return result;
    }

    private static double fittedArea(List<Rect> frames, double[] aspects) {
        double total = 0;
        for (int i = 0; i < frames.size(); i++) {
            Rect frame = frames.get(i);
            double scale = Math.min(frame.width() / aspects[i], frame.height());
            total += aspects[i] * scale * scale;
        }
        return total;
    }
}
