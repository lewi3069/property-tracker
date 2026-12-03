package com.fieldview.tv;

import android.graphics.Rect;
import java.util.List;

/** Aspect-aware rows for ordinary TV and landscape grids. */
final class CompactGridLayout {
    private static final double STANDARD_ASPECT = 16.0 / 9.0;

    private CompactGridLayout() {}

    static Rect[] fit(int width, int height, int inset, double[] reported, List<Rect> baseline) {
        if (reported == null || reported.length != baseline.size() || reported.length < 2
                || reported.length > 9 || width < 16 || height < 16) return null;
        double[] aspects = reported.clone();
        boolean mixed = false;
        double bestArea = .02 * width * height;
        for (int i = 0; i < aspects.length; i++) {
            double ratio = aspects[i];
            if (!(ratio >= .5 && ratio <= 5) || Math.abs(ratio - STANDARD_ASPECT) < .01)
                aspects[i] = STANDARD_ASPECT;
            mixed |= aspects[i] != STANDARD_ASPECT;
            bestArea += fittedArea(baseline.get(i), aspects[i]);
        }
        if (!mixed) return null;

        Rect[] best = null;
        for (int rows = 1; rows <= aspects.length; rows++) {
            int extras = aspects.length % rows;
            // Where rows differ by one camera, try both possible placements of the longer rows.
            for (int ordering = 0; ordering < (extras == 0 ? 1 : 2); ordering++) {
                Rect[] candidate = arrange(width, height, inset, aspects, rows, ordering == 1);
                double area = usableArea(candidate, aspects, width, height);
                if (area > bestArea) {
                    best = candidate;
                    bestArea = area;
                }
            }
        }
        return best;
    }

    private static Rect[] arrange(int width, int height, int inset, double[] aspects, int rows, boolean extrasLast) {
        int[] ends = new int[rows];
        double[] rowAspects = new double[rows];
        int extras = aspects.length % rows;
        double totalHeight = 0;
        for (int row = 0, index = 0; row < rows; row++) {
            int rank = extrasLast ? rows - 1 - row : row;
            ends[row] = index + aspects.length / rows + (rank < extras ? 1 : 0);
            while (index < ends[row]) rowAspects[row] += aspects[index++];
            totalHeight += 1 / rowAspects[row];
        }

        Rect[] result = new Rect[aspects.length];
        int top = 0;
        double rowHeight = 0;
        for (int row = 0, index = 0; row < rows; row++) {
            rowHeight += 1 / rowAspects[row];
            int bottom = row == rows - 1 ? height : (int) Math.round(height * rowHeight / totalHeight);
            int left = 0;
            double rowWidth = 0;
            while (index < ends[row]) {
                rowWidth += aspects[index];
                int right = index == ends[row] - 1 ? width : (int) Math.round(width * rowWidth / rowAspects[row]);
                result[index++] = new Rect(left + inset, top + inset, right - inset, bottom - inset);
                left = right;
            }
            top = bottom;
        }
        return result;
    }

    private static double usableArea(Rect[] candidate, double[] aspects, int width, int height) {
        double area = 0;
        for (int i = 0; i < candidate.length; i++) {
            Rect frame = candidate[i];
            double pictureWidth = Math.min(frame.width(), frame.height() * aspects[i]);
            if (pictureWidth < width / 8.0 || pictureWidth / aspects[i] < height / 8.0) return 0;
            area += fittedArea(frame, aspects[i]);
        }
        return area;
    }

    private static double fittedArea(Rect frame, double aspect) {
        double width = Math.min(frame.width(), frame.height() * aspect);
        return width * width / aspect;
    }
}
