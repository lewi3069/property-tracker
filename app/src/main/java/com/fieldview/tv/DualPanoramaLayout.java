package com.fieldview.tv;

import android.graphics.Rect;

/** Full-frame arrangements for the opt-in TV wall when two panoramas are active. */
final class DualPanoramaLayout {
    static final int DEFAULT = -1;
    static final int EXTRA_PREVIEW = -2;
    private static final double MAX_COLUMN_WIDTH = 7.0 / 8;

    private DualPanoramaLayout() {}

    /** Returns a preview index to stack with the active pair, EXTRA_PREVIEW, or DEFAULT. */
    static int choose(int width, int height, double[] aspects) {
        if (width < 16 || height < 16 || aspects.length < 6) return DEFAULT;
        for (int i = 0; i < 6; i++) if (!usableAspect(aspects[i])) return DEFAULT;

        Rect[] baseline = frames(width, height, aspects[0], aspects[1], DEFAULT, 0);
        double bestArea = area(baseline, aspects);
        double gainRequired = .02 * width * height;
        int best = DEFAULT;
        for (int preview = 2; preview < 6; preview++) {
            if (aspects[preview] <= 2.2) continue;
            Rect[] candidate = frames(width, height, aspects[0], aspects[1], preview, aspects[preview]);
            if (candidate[0].width() < .8 * baseline[0].width()) continue;
            double candidateArea = area(candidate, aspects);
            if (candidateArea > bestArea + (best == DEFAULT ? gainRequired : 0)) {
                best = preview;
                bestArea = candidateArea;
            }
        }
        if (aspects.length == 7 && usableAspect(aspects[6]) && upperBand(width, height, aspects[0], aspects[1])) {
            Rect[] candidate = frames(width, height, aspects[0], aspects[1], EXTRA_PREVIEW, 0);
            if (area(candidate, aspects) > bestArea + gainRequired) return EXTRA_PREVIEW;
        }
        return best;
    }

    private static boolean usableAspect(double aspect) { return aspect >= .5 && aspect <= 5; }

    private static boolean upperBand(int width, int height, double first, double second) {
        return (double) height / width / (1 / first + 1 / second) > MAX_COLUMN_WIDTH;
    }

    static Rect[] frames(int width, int height, double first, double second, int arrangement, double third) {
        double reciprocal = 1 / first + 1 / second;
        double natural = (double) height / width / reciprocal;
        double split = (1 / first) / reciprocal;
        if (arrangement >= 2) {
            double total = reciprocal + 1 / third;
            double side = clamp((double) height / width / total, .5, MAX_COLUMN_WIDTH);
            double firstBottom = (1 / first) / total;
            double secondBottom = reciprocal / total;
            Rect[] result = new Rect[6];
            result[0] = cell(0, 0, side, firstBottom, width, height);
            result[1] = cell(0, firstBottom, side, secondBottom, width, height);
            result[arrangement] = cell(0, secondBottom, side, 1, width, height);
            for (int i = 2, row = 0; i < 6; i++) {
                if (i == arrangement) continue;
                result[i] = cell(side, row / 3.0, 1, (row + 1) / 3.0, width, height);
                row++;
            }
            return result;
        }
        if (arrangement == DEFAULT && !(natural > MAX_COLUMN_WIDTH)) {
            double side = clamp(natural, .5, MAX_COLUMN_WIDTH);
            Rect[] result = new Rect[6];
            result[0] = cell(0, 0, side, split, width, height);
            result[1] = cell(0, split, side, 1, width, height);
            for (int i = 0; i < 4; i++) result[2 + i] = cell(side, i / 4.0, 1, (i + 1) / 4.0, width, height);
            return result;
        }
        // Reserve a full-width lower band when a full-height stack would crowd the sidebar.
        double side = clamp(.75 * natural, .5, .85);
        double bottom = clamp(side / natural, .25, .75);
        double middle = bottom * split;
        int sidebar = arrangement == EXTRA_PREVIEW ? 3 : 2;
        Rect[] result = new Rect[4 + sidebar];
        result[0] = cell(0, 0, side, middle, width, height);
        result[1] = cell(0, middle, side, bottom, width, height);
        for (int i = 0; i < sidebar; i++)
            result[2 + i] = cell(side, bottom * i / sidebar, 1, bottom * (i + 1) / sidebar, width, height);
        result[2 + sidebar] = cell(0, bottom, .5, 1, width, height);
        result[3 + sidebar] = cell(.5, bottom, 1, 1, width, height);
        return result;
    }

    private static double area(Rect[] frames, double[] aspects) {
        double total = 0;
        for (int i = 0; i < frames.length; i++) {
            Rect frame = frames[i];
            double fittedWidth = Math.min(frame.width(), frame.height() * aspects[i]);
            total += fittedWidth * fittedWidth / aspects[i];
        }
        return total;
    }

    private static double clamp(double value, double low, double high) {
        return value >= low ? Math.min(value, high) : low;
    }

    private static Rect cell(double left, double top, double right, double bottom, int width, int height) {
        int x = (int) (left * width), y = (int) (top * height);
        return new Rect(x, y, Math.max(x + 1, (int) (right * width)), Math.max(y + 1, (int) (bottom * height)));
    }
}
