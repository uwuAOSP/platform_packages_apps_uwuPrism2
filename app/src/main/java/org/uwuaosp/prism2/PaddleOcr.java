/*
 * SPDX-FileCopyrightText: The uwuAOSP Project
 * SPDX-License-Identifier: Apache-2.0
 */
package org.uwuaosp.prism2;

import ai.onnxruntime.*;
import android.content.res.AssetManager;
import android.graphics.Bitmap;
import android.graphics.RectF;
import java.io.*;
import java.nio.FloatBuffer;
import java.nio.charset.StandardCharsets;
import java.util.*;

/** Offline PP-OCRv6 tiny, specialized for horizontal screenshot text. */
public final class PaddleOcr implements AutoCloseable {
    public record Line(String text, RectF bounds) {}
    private static final float[] MEAN = {0.485f, 0.456f, 0.406f};
    private static final float[] STD = {0.229f, 0.224f, 0.225f};

    private List<String> dictionary;
    private OrtSession.SessionOptions options;
    private OrtSession det;
    private OrtSession rec;

    private void ensureLoaded(AssetManager assets) throws Exception {
        if (det != null && rec != null && dictionary != null) return;
        List<String> loadedDictionary = new ArrayList<>();
        loadedDictionary.add("");
        try (BufferedReader reader = new BufferedReader(new InputStreamReader(
                assets.open("ocr/dictionary.txt"), StandardCharsets.UTF_8))) {
            for (String entry; (entry = reader.readLine()) != null;) loadedDictionary.add(entry);
        }
        loadedDictionary.add(" ");
        OrtEnvironment env = OrtEnvironment.getEnvironment();
        OrtSession.SessionOptions sessionOptions = new OrtSession.SessionOptions();
        OrtSession detSession = null;
        OrtSession recSession = null;
        try {
            sessionOptions.setIntraOpNumThreads(2);
            detSession = env.createSession(asset(assets, "det"), sessionOptions);
            recSession = env.createSession(asset(assets, "rec"), sessionOptions);
            dictionary = loadedDictionary;
            options = sessionOptions;
            det = detSession;
            rec = recSession;
        } catch (Exception error) {
            if (recSession != null) recSession.close();
            if (detSession != null) detSession.close();
            sessionOptions.close();
            throw error;
        }
    }

    synchronized List<Line> recognize(AssetManager assets, Bitmap image) throws Exception {
        ensureLoaded(assets);
        OrtEnvironment env = OrtEnvironment.getEnvironment();
        List<RectF> boxes = detect(env, det, image);
        List<Line> result = new ArrayList<>();
        for (RectF box : boxes) {
            if (Thread.currentThread().isInterrupted()) throw new InterruptedException();
            int left = Math.max(0, Math.min(image.getWidth() - 1, (int) box.left));
            int top = Math.max(0, Math.min(image.getHeight() - 1, (int) box.top));
            int right = Math.max(left, Math.min(image.getWidth(), (int) Math.ceil(box.right)));
            int bottom = Math.max(top, Math.min(image.getHeight(), (int) Math.ceil(box.bottom)));
            int width = right - left;
            int height = bottom - top;
            if (width <= 0 || height <= 0) continue;
            Bitmap row = Bitmap.createBitmap(image, left, top, width, height);
            try {
                String text = decode(env, rec, row, dictionary);
                if (!text.trim().isEmpty()) result.add(new Line(text, box));
            } finally {
                if (row != image) row.recycle();
            }
        }
        return result;
    }

    @Override
    public synchronized void close() {
        try {
            if (rec != null) rec.close();
        } catch (OrtException ignored) {
        }
        try {
            if (det != null) det.close();
        } catch (OrtException ignored) {
        }
        if (options != null) options.close();
        rec = null;
        det = null;
        options = null;
        dictionary = null;
    }

    private static byte[] asset(AssetManager assets, String model) throws IOException {
        try (InputStream input = assets.open("ocr/" + model + ".onnx");
             ByteArrayOutputStream output = new ByteArrayOutputStream()) {
            byte[] buffer = new byte[16384];
            for (int n; (n = input.read(buffer)) != -1;) output.write(buffer, 0, n);
            return output.toByteArray();
        }
    }

    private static List<RectF> detect(OrtEnvironment env, OrtSession det, Bitmap bitmap)
            throws OrtException {
        float ratio = Math.min(1f, 1280f / Math.max(bitmap.getWidth(), bitmap.getHeight()));
        int w = Math.max(32, Math.round(bitmap.getWidth() * ratio / 32) * 32);
        int h = Math.max(32, Math.round(bitmap.getHeight() * ratio / 32) * 32);
        try (OnnxTensor input = tensor(env, bitmap, w, h, w, true);
             OrtSession.Result output = det.run(Collections.singletonMap(
                     det.getInputNames().iterator().next(), input))) {
            float[][] score = ((float[][][][]) output.get(0).getValue())[0][0];
            return boxes(score, bitmap.getWidth(), bitmap.getHeight());
        }
    }

    private static List<RectF> boxes(float[][] map, int imageWidth, int imageHeight) {
        int h = map.length, w = map[0].length;
        boolean[] seen = new boolean[w * h];
        int[] queue = new int[w * h];
        float sx = (float) imageWidth / w, sy = (float) imageHeight / h;
        List<RectF> boxes = new ArrayList<>();
        for (int first = 0; first < seen.length; first++) {
            if (seen[first] || map[first / w][first % w] < 0.2f) continue;
            int left = w, right = 0, top = h, bottom = 0, tail = 1;
            float confidence = 0;
            queue[0] = first;
            seen[first] = true;
            for (int head = 0; head < tail; head++) {
                int index = queue[head], x = index % w, y = index / w;
                left = Math.min(left, x);
                right = Math.max(right, x + 1);
                top = Math.min(top, y);
                bottom = Math.max(bottom, y + 1);
                confidence += map[y][x];
                for (int dy = -1; dy <= 1; dy++) {
                    int ny = y + dy;
                    if (ny < 0 || ny >= h) continue;
                    for (int dx = -1; dx <= 1; dx++) {
                        int nx = x + dx;
                        if (nx < 0 || nx >= w) continue;
                        int next = ny * w + nx;
                        if (!seen[next] && map[ny][nx] >= 0.2f) {
                            seen[next] = true;
                            queue[tail++] = next;
                        }
                    }
                }
            }
            int bw = right - left, bh = bottom - top;
            if (bw < 3 || bh < 3 || tail < 8 || confidence / tail < 0.4f) continue;
            float pad = 1.4f * bw * bh / (2 * (bw + bh));
            boxes.add(new RectF(Math.max(0, left - pad) * sx, Math.max(0, top - pad) * sy,
                    Math.min(w, right + pad) * sx, Math.min(h, bottom + pad) * sy));
            if (boxes.size() == 256) break;
        }
        boxes.sort(Comparator.comparingDouble((RectF r) -> r.centerY()).thenComparingDouble(r -> r.left));
        for (int start = 0; start < boxes.size();) {
            RectF anchor = boxes.get(start);
            int end = start + 1;
            while (end < boxes.size() && boxes.get(end).centerY() - anchor.centerY()
                    < Math.min(anchor.height(), boxes.get(end).height()) * .35f) end++;
            boxes.subList(start, end).sort(Comparator.comparingDouble(r -> r.left));
            start = end;
        }
        return boxes;
    }

    private static String decode(OrtEnvironment env, OrtSession rec, Bitmap row,
            List<String> dictionary) throws OrtException {
        int scaledWidth = Math.min(2048, Math.max(1,
                (int) Math.ceil(48.0 * row.getWidth() / row.getHeight())));
        int width = Math.max(320, ((scaledWidth + 7) / 8) * 8);
        try (OnnxTensor input = tensor(env, row, width, 48, scaledWidth, false);
             OrtSession.Result output = rec.run(Collections.singletonMap(
                     rec.getInputNames().iterator().next(), input))) {
            float[][] scores = ((float[][][]) output.get(0).getValue())[0];
            StringBuilder text = new StringBuilder();
            int previous = 0;
            float confidence = 0;
            int count = 0;
            for (float[] step : scores) {
                if (step.length != dictionary.size()) {
                    throw new IllegalStateException("OCR dictionary does not match the model");
                }
                int best = 0;
                for (int i = 1; i < step.length; i++) if (step[i] > step[best]) best = i;
                if (best != previous && best > 0) {
                    text.append(dictionary.get(best));
                    confidence += step[best];
                    count++;
                }
                previous = best;
            }
            return count > 0 && confidence / count >= 0.45f ? text.toString().trim() : "";
        }
    }

    private static OnnxTensor tensor(OrtEnvironment env, Bitmap src, int w, int h,
            int scaledWidth, boolean detection) throws OrtException {
        Bitmap scaled = Bitmap.createScaledBitmap(src, scaledWidth, h, true);
        int[] pixels = new int[scaledWidth * h];
        scaled.getPixels(pixels, 0, scaledWidth, 0, 0, scaledWidth, h);
        if (scaled != src) scaled.recycle();
        float[] values = new float[3 * w * h];
        for (int y = 0; y < h; y++) {
            for (int x = 0; x < scaledWidth; x++) {
                int color = pixels[y * scaledWidth + x];
                for (int ch = 0; ch < 3; ch++) {
                    float value = ((color >> (8 * ch)) & 255) / 255f;
                    values[ch * w * h + y * w + x] = detection
                            ? (value - MEAN[ch]) / STD[ch] : (value - 0.5f) * 2f;
                }
            }
        }
        return OnnxTensor.createTensor(env, FloatBuffer.wrap(values), new long[]{1, 3, h, w});
    }
}
