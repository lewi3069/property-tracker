package com.fieldview.tv;

import android.graphics.Rect;
import java.util.List;

/** Aspect-aware variant of the 13-camera wall, using the same camera order. */
final class OverviewLayout {
    private static final double STANDARD_ASPECT = 16.0 / 9.0;
    // Camera indices in the existing overview, in top-to-bottom or left-to-right order.
    private static final int[] LEFT = {1, 5, 7, 9};
    private static final int[] RIGHT = {4, 6, 8, 12};

    private OverviewLayout() {}

    static Rect[] fit(int width, int height, double[] reported, List<Rect> baseline) {
        if (reported == null || reported.length != 13 || width < 16 || height < 16) return null;
        double[] aspects = reported.clone();
        boolean mixed = false;
        for (int i = 0; i < aspects.length; i++) {
            double ratio = aspects[i];
            if (!(ratio >= .5 && ratio <= 5) || Math.abs(ratio - STANDARD_ASPECT) < .01)
                aspects[i] = STANDARD_ASPECT;
            mixed |= aspects[i] != STANDARD_ASPECT;
        }
        if (!mixed) return null;

        double leftHeight = heightPerUnitWidth(LEFT, aspects);
        double rightHeight = heightPerUnitWidth(RIGHT, aspects);
        double topHeight = 1 / (aspects[2] + aspects[3]);
        double centerHeight = 1 / aspects[0];
        double bottomHeight = 1 / (aspects[10] + aspects[11]);
        double middleHeight = topHeight + centerHeight + bottomHeight;
        // Each stack's preferred width is proportional to the width at which its pictures fill the wall height.
        double totalWidth = 1 / leftHeight + 1 / middleHeight + 1 / rightHeight;
        int middleLeft = (int) Math.round(width / leftHeight / totalWidth);
        int middleRight = (int) Math.round(width * (1 / leftHeight + 1 / middleHeight) / totalWidth);
        int centerTop = (int) Math.round(height * topHeight / middleHeight);
        int centerBottom = (int) Math.round(height * (topHeight + centerHeight) / middleHeight);

        Rect[] candidate = new Rect[13];
        candidate[0] = new Rect(middleLeft, centerTop, middleRight, centerBottom);
        fitColumn(candidate, LEFT, aspects, 0, middleLeft, height, leftHeight);
        fitColumn(candidate, RIGHT, aspects, middleRight, width, height, rightHeight);
        fitPair(candidate, aspects, 2, middleLeft, middleRight, 0, centerTop);
        fitPair(candidate, aspects, 10, middleLeft, middleRight, centerBottom, height);

        if (!candidate[0].contains(width / 2, height / 2)
                || fittedArea(candidate[0], aspects[0]) < fittedArea(baseline.get(0), aspects[0])) return null;
        double improvement = 0;
        for (int i = 0; i < candidate.length; i++) {
            Rect tile = candidate[i];
            // Reject badly compressed thumbnails on unusual walls or with extreme aspect combinations.
            if (Math.min(tile.width(), tile.height() * aspects[i]) < width / 10.0
                    || Math.min(tile.height(), tile.width() / aspects[i]) < height / 10.0) return null;
            improvement += fittedArea(tile, aspects[i]) - fittedArea(baseline.get(i), aspects[i]);
        }
        return improvement > .02 * width * height ? candidate : null;
    }

    private static double heightPerUnitWidth(int[] indices, double[] aspects) {
        double height = 0;
        for (int index : indices) height += 1 / aspects[index];
        return height;
    }

    private static void fitColumn(Rect[] candidate, int[] indices, double[] aspects, int left, int right,
                                  int height, double total) {
        int top = 0;
        double cumulative = 0;
        for (int i = 0; i < indices.length; i++) {
            int index = indices[i];
            cumulative += 1 / aspects[index];
            int bottom = i == indices.length - 1 ? height : (int) Math.round(height * cumulative / total);
            candidate[index] = new Rect(left, top, right, bottom);
            top = bottom;
        }
    }

    private static void fitPair(Rect[] candidate, double[] aspects, int first, int left, int right, int top, int bottom) {
        int split = left + (int) Math.round((right - left) * aspects[first] / (aspects[first] + aspects[first + 1]));
        candidate[first] = new Rect(left, top, split, bottom);
        candidate[first + 1] = new Rect(split, top, right, bottom);
    }

    private static double fittedArea(Rect tile, double aspect) {
        double width = Math.min(tile.width(), tile.height() * aspect);
        return width * width / aspect;
    }
}
