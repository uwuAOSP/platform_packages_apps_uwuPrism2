/*
 * SPDX-FileCopyrightText: The uwuAOSP Project
 * SPDX-License-Identifier: Apache-2.0
 */
package org.uwuaosp.prism2;

import android.graphics.Matrix;
import android.graphics.Paint;
import android.graphics.RectF;
import android.icu.text.BreakIterator;
import java.util.List;
import java.util.Locale;

/** Maps reading-order text offsets to the detected line rectangles. */
final class OcrSelection {
    record Position(int line, int offset) implements Comparable<Position> {
        @Override public int compareTo(Position other) {
            return line == other.line ? Integer.compare(offset, other.offset)
                    : Integer.compare(line, other.line);
        }
    }

    private final List<PaddleOcr.Line> lines;
    private final Paint measure = new Paint(Paint.ANTI_ALIAS_FLAG);
    Position start;
    Position end;

    OcrSelection(List<PaddleOcr.Line> lines) {
        this.lines = lines;
        measure.setTextSize(48);
    }

    RectF lineBounds(Matrix transform, int line) {
        RectF bounds = new RectF();
        transform.mapRect(bounds, lines.get(line).bounds());
        return bounds;
    }

    boolean selectWord(Matrix transform, float x, float y) {
        for (int i = 0; i < lines.size(); i++) {
            RectF rect = lineBounds(transform, i);
            if (!rect.contains(x, y)) continue;
            String text = lines.get(i).text();
            if (text.isEmpty()) continue;
            int offset = Math.min(text.length() - 1, offsetAt(i, rect, x, false));
            BreakIterator words = BreakIterator.getWordInstance(Locale.getDefault());
            words.setText(text);
            int left = words.preceding(offset + 1);
            int right = words.following(offset);
            start = new Position(i, left);
            end = new Position(i, right);
            return true;
        }
        return false;
    }

    void moveHandle(Matrix transform, boolean leading, float x, float y) {
        int line = 0;
        float best = Float.MAX_VALUE;
        for (int i = 0; i < lines.size(); i++) {
            RectF rect = lineBounds(transform, i);
            float dx = Math.max(0, Math.max(rect.left - x, x - rect.right));
            float dy = Math.max(0, Math.max(rect.top - y, y - rect.bottom));
            float distance = dx * dx + dy * dy * 4;
            if (distance < best) { best = distance; line = i; }
        }
        Position next = new Position(line, offsetAt(line, lineBounds(transform, line), x, true));
        if (leading && next.compareTo(end) < 0) start = next;
        if (!leading && next.compareTo(start) > 0) end = next;
    }

    RectF highlight(Matrix transform, int line) {
        RectF rect = lineBounds(transform, line);
        float left = line == start.line ? xAt(rect, start) : rect.left;
        float right = line == end.line ? xAt(rect, end) : rect.right;
        rect.left = left;
        rect.right = right;
        return rect;
    }

    float xAt(RectF rect, Position position) {
        String text = lines.get(position.line).text();
        return rect.left + rect.width() * width(text, position.offset) / width(text, text.length());
    }

    String text() {
        StringBuilder text = new StringBuilder();
        for (int i = start.line; i <= end.line; i++) {
            String line = lines.get(i).text();
            if (i != start.line) text.append('\n');
            text.append(line, i == start.line ? start.offset : 0, i == end.line ? end.offset : line.length());
        }
        return text.toString();
    }

    private float width(String text, int end) {
        return end == 0 ? 0 : Math.max(.01f, measure.measureText(text, 0, end));
    }

    private int offsetAt(int line, RectF rect, float x, boolean nearest) {
        String text = lines.get(line).text();
        float target = (x - rect.left) / Math.max(.01f, rect.width()) * width(text, text.length());
        BreakIterator clusters = BreakIterator.getCharacterInstance(Locale.ROOT);
        clusters.setText(text);
        int previous = 0;
        float lastWidth = 0;
        for (int next = clusters.next(); next != BreakIterator.DONE; next = clusters.next()) {
            float nextWidth = width(text, next);
            if (target < nextWidth) return nearest && target >= (lastWidth + nextWidth) / 2 ? next : previous;
            previous = next;
            lastWidth = nextWidth;
        }
        return text.length();
    }
}
