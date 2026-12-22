/*
 * SPDX-FileCopyrightText: The uwuAOSP Project
 * SPDX-License-Identifier: Apache-2.0
 */
package org.uwuaosp.prism2;

import android.content.Context;
import android.graphics.*;
import android.graphics.drawable.Drawable;
import android.view.ActionMode;
import android.view.GestureDetector;
import android.view.HapticFeedbackConstants;
import android.view.Menu;
import android.view.MenuItem;
import android.view.MotionEvent;
import android.view.ScaleGestureDetector;
import android.view.View;
import android.view.ViewConfiguration;
import java.util.ArrayList;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;

public final class EditorCanvas extends View {
    public enum Tool { IDLE, CROP, PEN, HIGHLIGHTER, MOSAIC, TEXT, OCR }
    private static final float PEN_WIDTH = 24f;
    private static final float HIGHLIGHTER_WIDTH = 2 * PEN_WIDTH;
    private static final int HIGHLIGHTER_ALPHA = 96;
    private record Edit(Tool tool, RectF rect, Path path, float width, int color, String text,
            int turns, int stickerId) {
        Edit(Tool tool, RectF rect, Path path, float width, int color, String text) {
            this(tool, rect, path, width, color, text, 0, 0);
        }
        Edit(Tool tool, RectF rect, Path path, float width, int color, String text, int turns) {
            this(tool, rect, path, width, color, text, turns, 0);
        }
    }
    private final ArrayList<Edit> edits = new ArrayList<>();
    private final ArrayList<Edit> redo = new ArrayList<>();
    private final LinkedHashMap<Integer, Edit> stickers = new LinkedHashMap<>();
    private final Typeface stickerTypeface = Typeface.create("sans-serif-medium", Typeface.NORMAL);
    private Edit stickerPreview;
    private int nextStickerId;
    private int selectedSticker;
    private int tappedSticker;
    private long stickerTapTime;
    private Edit dragSticker;
    private boolean stickerMoved, removeStickerOnUp, typingSticker;
    private float dragImageX, dragImageY;
    private final Paint paint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint imagePaint = new Paint(Paint.FILTER_BITMAP_FLAG);
    private final RectF crop = new RectF();
    private final RectF cropDraft = new RectF();
    private int cropRotation;
    private int cropHandle = -1;
    private float handleOffsetCropX, handleOffsetCropY;
    private final Matrix matrix = new Matrix();
    private final Matrix outputMatrix = new Matrix();
    private final RectF outputBounds = new RectF();
    private final ScaleGestureDetector pinch;
    private final GestureDetector previewGestures;
    private final Drawable closeIcon;
    private Bitmap image;
    private final java.util.Map<Integer, BitmapShader> mosaicShaders = new java.util.HashMap<>();
    private Edit pending;
    private float lastX, lastY, panX, panY, zoom = 1, scale = 1;
    private Tool tool = Tool.IDLE;
    private List<PaddleOcr.Line> lines = Collections.emptyList();
    private OcrSelection selection;
    private ActionMode selectionMode;
    private int draggingHandle = -1;
    private float handleOffsetX, handleOffsetY;
    private int turns;
    private boolean multiTouch;
    private float focusX, focusY;
    int ink = Color.RED;
    int textColor = Color.WHITE;
    private static final int MOSAIC_BLOCK_SIZE = 18;
    boolean mosaicInk;
    int highlightInk = Color.YELLOW;
    float penWidth = PEN_WIDTH;
    float highlighterWidth = HIGHLIGHTER_WIDTH;
    float textSize = 36;
    int highlightColor;
    int selectionColor;
    int stickerActionColor;
    int overlayColor;
    Runnable changed = () -> {};
    Runnable stickerSelectionChanged = () -> {};
    java.util.function.BiConsumer<Bitmap, Rect> cropChanged = (bitmap, bounds) -> {};
    java.util.function.Consumer<String> copyOcrText = text -> {};
    java.util.function.Consumer<String> textRequested = text -> {};

    EditorCanvas(Context context) {
        super(context);
        setContentDescription(context.getString(R.string.canvas));
        closeIcon = context.getDrawable(R.drawable.ic_close);
        pinch = new ScaleGestureDetector(context, new ScaleGestureDetector.SimpleOnScaleGestureListener() {
            @Override public boolean onScaleBegin(ScaleGestureDetector detector) {
                focusX = detector.getFocusX();
                focusY = detector.getFocusY();
                return true;
            }
            @Override public boolean onScale(ScaleGestureDetector detector) {
                zoomAt(detector.getScaleFactor(), focusX, focusY, detector.getFocusX(), detector.getFocusY());
                focusX = detector.getFocusX();
                focusY = detector.getFocusY();
                return true;
            }
        });
        pinch.setQuickScaleEnabled(false);
        previewGestures = new GestureDetector(context, new GestureDetector.SimpleOnGestureListener() {
            @Override public boolean onDown(MotionEvent event) { return true; }
            @Override public boolean onDoubleTap(MotionEvent event) {
                if (tool != Tool.IDLE) return false;
                resetView();
                return true;
            }
            @Override public void onLongPress(MotionEvent event) {
                if (tool != Tool.OCR || multiTouch || lines.isEmpty()) return;
                updateMatrix();
                OcrSelection next = new OcrSelection(lines);
                if (next.selectWord(matrix, event.getX(), event.getY())) {
                    selection = next;
                    performHapticFeedback(HapticFeedbackConstants.LONG_PRESS);
                    if (selectionMode == null) selectionMode = startActionMode(selectionActions(), ActionMode.TYPE_FLOATING);
                    if (selectionMode != null) selectionMode.invalidateContentRect();
                    invalidate();
                }
            }
            @Override public boolean onSingleTapUp(MotionEvent event) {
                return tool == Tool.OCR && clearOcrSelection();
            }
        });
    }

    boolean canUndo() { return !edits.isEmpty(); }
    boolean canRedo() { return !redo.isEmpty(); }
    void clearImage() {
        image = null;
        edits.clear();
        redo.clear();
        resetStickers();
        mosaicShaders.clear();
        pending = null;
        setLines(Collections.emptyList());
    }
    void setImage(Bitmap source) {
        image = source;
        mosaicShaders.clear();
        edits.clear();
        redo.clear();
        resetStickers();
        pending = null;
        setLines(Collections.emptyList());
        updateCrop();
        resetView();
    }

    void setTool(Tool next) {
        if (next != Tool.OCR) clearOcrSelection();
        if (next != Tool.TEXT) {
            selectedSticker = 0;
            typingSticker = false;
            clearStickerGesture();
            stickerPreview = null;
        }
        tool = next;
        pending = null;
        cropHandle = -1;
        if (next == Tool.CROP) {
            cropDraft.set(crop);
            cropRotation = 0;
            resetView();
        }
        invalidate();
    }

    void setLines(List<PaddleOcr.Line> result) {
        clearOcrSelection();
        lines = result;
        invalidate();
    }

    boolean clearOcrSelection() {
        if (selection == null && selectionMode == null) return false;
        if (selectionMode != null) selectionMode.finish();
        selection = null;
        draggingHandle = -1;
        invalidate();
        return true;
    }

    private ActionMode.Callback2 selectionActions() {
        return new ActionMode.Callback2() {
            @Override public boolean onCreateActionMode(ActionMode mode, Menu menu) {
                menu.add(Menu.NONE, android.R.id.copy, Menu.NONE, android.R.string.copy)
                        .setShowAsAction(MenuItem.SHOW_AS_ACTION_ALWAYS);
                return true;
            }
            @Override public boolean onPrepareActionMode(ActionMode mode, Menu menu) { return false; }
            @Override public boolean onActionItemClicked(ActionMode mode, MenuItem item) {
                if (item.getItemId() != android.R.id.copy || selection == null) return false;
                String text = selection.text();
                mode.finish();
                copyOcrText.accept(text);
                return true;
            }
            @Override public void onDestroyActionMode(ActionMode mode) {
                selectionMode = null;
                selection = null;
                draggingHandle = -1;
                invalidate();
            }
            @Override public void onGetContentRect(ActionMode mode, View view, Rect outRect) {
                if (selection == null) { super.onGetContentRect(mode, view, outRect); return; }
                updateMatrix();
                RectF bounds = selection.highlight(matrix, selection.start.line());
                for (int i = selection.start.line() + 1; i <= selection.end.line(); i++) {
                    bounds.union(selection.highlight(matrix, i));
                }
                if (!bounds.intersect(0, 0, getWidth(), getHeight())) {
                    outRect.setEmpty();
                } else bounds.roundOut(outRect);
            }
        };
    }

    private void resetStickers() {
        stickers.clear();
        nextStickerId = selectedSticker = tappedSticker = 0;
        typingSticker = false;
        clearStickerGesture();
        stickerPreview = null;
    }

    void openTextWorkspace() {
        for (Edit sticker : stickers.values()) {
            if (sticker.text != null) {
                selectSticker(sticker.stickerId);
                invalidate();
                return;
            }
        }
        newSticker();
    }

    void newSticker() {
        if (tool != Tool.TEXT || typingSticker) return;
        updateMatrix();
        RectF shown = new RectF();
        matrix.mapRect(shown, crop);
        if (!shown.intersect(0, 0, getWidth(), getHeight())) {
            resetView();
            updateMatrix();
            matrix.mapRect(shown, crop);
        }
        Matrix inverse = new Matrix();
        matrix.invert(inverse);
        float[] point = {shown.centerX(), shown.centerY()};
        inverse.mapPoints(point);
        int id = ++nextStickerId;
        stickerPreview = new Edit(Tool.TEXT, stickerPoint(point[0], point[1]),
                null, textSize, textColor, "", turns, id);
        selectSticker(id);
        typingSticker = true;
        textRequested.accept("");
        invalidate();
    }

    void previewStickerText(String text) {
        if (!typingSticker || stickerPreview == null) return;
        Edit sticker = stickerPreview;
        stickerPreview = reviseSticker(sticker, sticker.rect, sticker.width, sticker.color, text);
        invalidate();
    }

    void finishStickerText() {
        if (!typingSticker) return;
        Edit draft = stickerPreview;
        typingSticker = false;
        stickerPreview = null;
        if (draft != null && !draft.text.trim().isEmpty() && !draft.equals(stickers.get(draft.stickerId))) {
            commit(draft);
        } else if (!stickers.containsKey(selectedSticker)) {
            selectSticker(0);
        }
        textRequested.accept(null);
        invalidate();
    }

    void previewStickerSize(float size) {
        textSize = size;
        Edit sticker = selectedSticker();
        if (sticker != null) {
            stickerPreview = reviseSticker(sticker, sticker.rect, size, sticker.color, sticker.text);
            invalidate();
        }
    }

    void commitStickerStyle() {
        if (typingSticker || stickerPreview == null) return;
        Edit draft = stickerPreview;
        stickerPreview = null;
        if (!draft.equals(stickers.get(draft.stickerId))) commit(draft);
    }

    void setStickerColor(int color) {
        textColor = color;
        Edit sticker = selectedSticker();
        if (sticker != null) {
            stickerPreview = reviseSticker(sticker, sticker.rect, sticker.width, color, sticker.text);
            commitStickerStyle();
            invalidate();
        }
    }

    private Edit selectedSticker() {
        Edit sticker = stickerPreview != null ? stickerPreview : stickers.get(selectedSticker);
        return sticker == null || sticker.text == null ? null : sticker;
    }

    float selectedTextSize() {
        Edit sticker = selectedSticker();
        return sticker != null ? sticker.width : textSize;
    }

    int selectedTextColor() {
        Edit sticker = selectedSticker();
        return sticker != null ? sticker.color : textColor;
    }

    private void selectSticker(int id) {
        if (selectedSticker == id) return;
        selectedSticker = id;
        stickerSelectionChanged.run();
    }

    private static RectF stickerPoint(float x, float y) { return new RectF(x, y, x, y); }

    private static Edit reviseSticker(Edit sticker, RectF point, float size, int color, String text) {
        return new Edit(Tool.TEXT, point, null, size, color, text, sticker.turns, sticker.stickerId);
    }

    void rotateCrop(int quarterTurns) {
        if (tool != Tool.CROP) return;
        cropRotation = Math.floorMod(cropRotation + quarterTurns, 4);
        resetView();
    }

    void applyCrop() {
        if (tool != Tool.CROP || (cropRotation == 0 && cropDraft.equals(crop))) return;
        commit(new Edit(Tool.CROP, new RectF(cropDraft), null, 0, 0, null, cropRotation));
    }

    private void commit(Edit edit) {
        edits.add(edit);
        redo.clear();
        historyChanged(edit);
    }

    void undo() {
        if (edits.isEmpty()) return;
        Edit edit = edits.remove(edits.size() - 1);
        redo.add(edit);
        historyChanged(edit);
    }

    void redo() {
        if (redo.isEmpty()) return;
        Edit edit = redo.remove(redo.size() - 1);
        edits.add(edit);
        historyChanged(edit);
    }

    private void historyChanged(Edit edit) {
        if (edit.tool == Tool.TEXT) {
            stickers.clear();
            for (Edit operation : edits) {
                if (operation.tool == Tool.TEXT) stickers.put(operation.stickerId, operation);
            }
        }
        if (edit.tool == Tool.CROP) {
            updateCrop();
            resetView();
        }
        changed.run();
        if (edit.tool == Tool.CROP) {
            Rect bounds = new Rect();
            crop.roundOut(bounds);
            cropChanged.accept(image, bounds);
        }
        invalidate();
    }

    void resetView() {
        zoom = 1;
        panX = panY = 0;
        invalidate();
    }

    private void clampPan() {
        float maxX = outputBounds.width() * scale / 2f;
        float maxY = outputBounds.height() * scale / 2f;
        panX = clamp(panX, -maxX, maxX);
        panY = clamp(panY, -maxY, maxY);
    }

    private void zoomAt(float factor, float oldX, float oldY, float newX, float newY) {
        float old = zoom;
        zoom = Math.max(0.5f, Math.min(8, zoom * factor));
        float cx = getWidth() / 2f, cy = getHeight() / 2f;
        panX = newX - cx + (panX + cx - oldX) * zoom / old;
        panY = newY - cy + (panY + cy - oldY) * zoom / old;
        updateMatrix();
        clampPan();
        if (selectionMode != null) selectionMode.invalidateContentRect();
        invalidate();
    }

    private void updateCrop() {
        crop.set(0, 0, image.getWidth(), image.getHeight());
        turns = 0;
        for (Edit edit : edits) {
            if (edit.tool == Tool.CROP) {
                crop.set(edit.rect);
                turns = (turns + edit.turns) % 4;
            }
        }
        outputMatrix.setRotate(turns * 90f);
        outputMatrix.mapRect(outputBounds, crop);
        outputMatrix.postTranslate(-outputBounds.left, -outputBounds.top);
    }

    private void updateMatrix() {
        if (tool == Tool.CROP) {
            RectF previewBounds = new RectF();
            matrix.setRotate((turns + cropRotation) * 90f);
            matrix.mapRect(previewBounds, crop);
            float margin = 16 * getResources().getDisplayMetrics().density;
            scale = Math.min(Math.max(1, getWidth() - 2 * margin) / previewBounds.width(),
                    Math.max(1, getHeight() - 2 * margin) / previewBounds.height());
            matrix.postTranslate(-previewBounds.left, -previewBounds.top);
            matrix.postScale(scale, scale);
            matrix.postTranslate((getWidth() - previewBounds.width() * scale) / 2f,
                    (getHeight() - previewBounds.height() * scale) / 2f);
            return;
        }
        scale = Math.min(Math.max(1, getWidth()) / outputBounds.width(),
                Math.max(1, getHeight()) / outputBounds.height()) * zoom;
        matrix.set(outputMatrix);
        matrix.postScale(scale, scale);
        matrix.postTranslate((getWidth() - outputBounds.width() * scale) / 2f + panX,
                (getHeight() - outputBounds.height() * scale) / 2f + panY);
    }

    @Override protected void onDraw(Canvas canvas) {
        super.onDraw(canvas);
        if (image == null) return;
        updateMatrix();
        int save = canvas.save();
        canvas.concat(matrix);
        canvas.clipRect(crop);
        drawImage(canvas, true);
        if (tool == Tool.CROP) {
            canvas.save();
            canvas.clipOutRect(cropDraft);
            canvas.drawColor(overlayColor);
            canvas.restore();
        }
        if (pending != null) {
            drawEdit(canvas, pending);
        }
        if (tool == Tool.OCR && !lines.isEmpty()) {
            canvas.save();
            for (PaddleOcr.Line line : lines) canvas.clipOutRect(line.bounds());
            canvas.drawColor(overlayColor);
            canvas.restore();
            for (PaddleOcr.Line line : lines) outline(canvas, line.bounds(), highlightColor);
        }
        canvas.restoreToCount(save);
        if (tool == Tool.CROP) drawCropHandles(canvas);
        if (tool == Tool.OCR && selection != null) drawOcrSelection(canvas);
        if (tool == Tool.TEXT) drawStickerSelection(canvas);
    }

    private PointF handleAnchor(boolean leading) {
        OcrSelection.Position pos = leading ? selection.start : selection.end;
        RectF line = selection.lineBounds(matrix, pos.line());
        return new PointF(selection.xAt(line, pos), line.bottom);
    }

    private float handleRadius() { return 9 * getResources().getDisplayMetrics().density; }

    private void drawOcrSelection(Canvas canvas) {
        paint.setShader(null);
        paint.setStyle(Paint.Style.FILL);
        paint.setColor(selectionColor);
        paint.setAlpha(96);
        for (int i = selection.start.line(); i <= selection.end.line(); i++) {
            canvas.drawRect(selection.highlight(matrix, i), paint);
        }
        paint.setAlpha(255);
        float r = handleRadius();
        for (boolean leading : new boolean[]{true, false}) {
            PointF anchor = handleAnchor(leading);
            float cx = anchor.x + (leading ? -r : r);
            canvas.drawCircle(cx, anchor.y + r, r, paint);
            canvas.drawRect(Math.min(cx, anchor.x), anchor.y, Math.max(cx, anchor.x), anchor.y + r, paint);
        }
    }

    private boolean onSelectionHandleTouch(MotionEvent event) {
        if (selection == null) return false;
        updateMatrix();
        switch (event.getActionMasked()) {
            case MotionEvent.ACTION_DOWN -> {
                float r = handleRadius();
                double nearest = r * 2.7;
                for (int i = 0; i < 2; i++) {
                    PointF anchor = handleAnchor(i == 0);
                    double distance = Math.hypot(event.getX() - anchor.x + (i == 0 ? r : -r),
                            event.getY() - anchor.y - r);
                    if (distance <= nearest) {
                        nearest = distance;
                        draggingHandle = i;
                        handleOffsetX = anchor.x - event.getX();
                        handleOffsetY = anchor.y - event.getY() - r / 2;
                    }
                }
                if (draggingHandle < 0) return false;
            }
            case MotionEvent.ACTION_MOVE -> {
                if (draggingHandle < 0) return false;
                selection.moveHandle(matrix, draggingHandle == 0,
                        event.getX() + handleOffsetX, event.getY() + handleOffsetY);
                invalidate();
            }
            case MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL, MotionEvent.ACTION_POINTER_DOWN -> {
                if (draggingHandle < 0) return false;
                draggingHandle = -1;
                if (selectionMode != null) {
                    selectionMode.invalidateContentRect();
                    selectionMode.hide(0);
                }
                return true;
            }
            default -> { return draggingHandle >= 0; }
        }
        if (selectionMode != null) selectionMode.hide(1000);
        return true;
    }

    private void drawCropHandles(Canvas canvas) {
        RectF frame = new RectF();
        matrix.mapRect(frame, cropDraft);
        float dp = getResources().getDisplayMetrics().density;
        paint.setShader(null);
        paint.setStyle(Paint.Style.STROKE);
        paint.setStrokeCap(Paint.Cap.BUTT);
        // Rule-of-thirds grid lines.
        paint.setColor(0x80FFFFFF);
        paint.setStrokeWidth(dp);
        for (int i = 1; i <= 2; i++) {
            float x = frame.left + frame.width() * i / 3f;
            float y = frame.top + frame.height() * i / 3f;
            canvas.drawLine(x, frame.top, x, frame.bottom, paint);
            canvas.drawLine(frame.left, y, frame.right, y, paint);
        }
        paint.setColor(Color.WHITE);
        canvas.drawRect(frame, paint);
        paint.setStrokeWidth(4 * dp);
        paint.setStrokeCap(Paint.Cap.ROUND);
        float w = Math.min(26 * dp, frame.width() / 2);
        float h = Math.min(26 * dp, frame.height() / 2);
        for (int i = 0; i < 4; i++) {
            boolean right = (i & 1) != 0, bottom = (i & 2) != 0;
            float x = right ? frame.right : frame.left;
            float y = bottom ? frame.bottom : frame.top;
            canvas.drawLine(x, y, x + (right ? -w : w), y, paint);
            canvas.drawLine(x, y, x, y + (bottom ? -h : h), paint);
        }
        // Edge midpoint handles.
        float ew = Math.min(14 * dp, frame.width() / 4);
        float eh = Math.min(14 * dp, frame.height() / 4);
        float cx = frame.centerX(), cy = frame.centerY();
        canvas.drawLine(cx - ew, frame.top, cx + ew, frame.top, paint);
        canvas.drawLine(cx - ew, frame.bottom, cx + ew, frame.bottom, paint);
        canvas.drawLine(frame.left, cy - eh, frame.left, cy + eh, paint);
        canvas.drawLine(frame.right, cy - eh, frame.right, cy + eh, paint);
        paint.setStyle(Paint.Style.FILL);
    }

    private void outline(Canvas canvas, RectF rect, int color) {
        paint.setShader(null);
        paint.setColor(color);
        paint.setStyle(Paint.Style.STROKE);
        paint.setStrokeWidth(2f / scale);
        float pad = 2f / scale;
        float radius = 6f / scale;
        canvas.drawRoundRect(rect.left - pad, rect.top - pad,
                rect.right + pad, rect.bottom + pad, radius, radius, paint);
        paint.setStyle(Paint.Style.FILL);
    }

    private void drawImage(Canvas canvas, boolean preview) {
        paint.setShader(null);
        paint.setStyle(Paint.Style.FILL);
        paint.setColor(Color.WHITE);
        canvas.drawRect(crop, paint);
        canvas.drawBitmap(image, 0, 0, imagePaint);
        java.util.Set<Integer> drawn = new java.util.HashSet<>();
        for (Edit edit : edits) {
            if (edit.tool != Tool.TEXT) {
                drawEdit(canvas, edit);
            } else if (drawn.add(edit.stickerId)) {
                Edit sticker = preview && stickerPreview != null && stickerPreview.stickerId == edit.stickerId
                        ? stickerPreview : stickers.get(edit.stickerId);
                if (sticker != null && sticker.text != null) drawEdit(canvas, sticker);
            }
        }
        if (preview && stickerPreview != null && !drawn.contains(stickerPreview.stickerId)) {
            drawEdit(canvas, stickerPreview);
        }
    }

    private void drawEdit(Canvas canvas, Edit edit) {
        if (edit.tool == Tool.CROP) return;
        paint.setShader(null);
        paint.setFilterBitmap(true);
        paint.setColor(edit.color);
        paint.setStyle(Paint.Style.FILL);
        if (edit.tool == Tool.TEXT) {
            if (edit.text.isEmpty()) return;
            paint.setTypeface(stickerTypeface);
            paint.setTextSize(edit.width);
            paint.setTextAlign(Paint.Align.CENTER);
            Paint.FontMetrics metrics = paint.getFontMetrics();
            paint.setShadowLayer(edit.width * .07f, 0, edit.width * .045f, 0x99000000);
            canvas.save();
            canvas.rotate(-edit.turns * 90f, edit.rect.left, edit.rect.top);
            canvas.drawText(edit.text, edit.rect.left,
                    edit.rect.top - (metrics.ascent + metrics.descent) / 2, paint);
            canvas.restore();
            paint.clearShadowLayer();
            paint.setTextAlign(Paint.Align.LEFT);
            return;
        }
        if (edit.rect != null) {
            canvas.drawRect(edit.rect, paint);
            return;
        }
        if (edit.tool == Tool.HIGHLIGHTER) {
            paint.setAlpha(HIGHLIGHTER_ALPHA);
        }
        if (edit.tool == Tool.MOSAIC) {
            BitmapShader shader = mosaicShaders.get(edit.color);
            if (shader == null) {
                Bitmap pixels = Bitmap.createScaledBitmap(image, Math.max(1, image.getWidth() / edit.color),
                        Math.max(1, image.getHeight() / edit.color), false);
                shader = new BitmapShader(pixels, Shader.TileMode.CLAMP, Shader.TileMode.CLAMP);
                Matrix pixelMatrix = new Matrix();
                pixelMatrix.setScale((float) image.getWidth() / pixels.getWidth(),
                        (float) image.getHeight() / pixels.getHeight());
                shader.setLocalMatrix(pixelMatrix);
                mosaicShaders.put(edit.color, shader);
            }
            paint.setColor(Color.WHITE);
            paint.setFilterBitmap(false);
            paint.setShader(shader);
        }
        paint.setStrokeWidth(edit.width);
        paint.setStrokeCap(Paint.Cap.ROUND);
        paint.setStrokeJoin(Paint.Join.ROUND);
        paint.setStyle(Paint.Style.STROKE);
        canvas.drawPath(edit.path, paint);
        paint.setShader(null);
        paint.setFilterBitmap(true);
        paint.setStyle(Paint.Style.FILL);
    }

    Bitmap render() {
        int width = Math.max(1, (int) Math.ceil(outputBounds.width()));
        int height = Math.max(1, (int) Math.ceil(outputBounds.height()));
        Bitmap result = Bitmap.createBitmap(width, height, Bitmap.Config.ARGB_8888);
        Canvas canvas = new Canvas(result);
        canvas.concat(outputMatrix);
        canvas.clipRect(crop);
        drawImage(canvas, false);
        return result;
    }

    private RectF stickerBounds(Edit sticker) {
        paint.setTypeface(stickerTypeface);
        paint.setTextSize(sticker.width);
        Paint.FontMetrics metrics = paint.getFontMetrics();
        float halfW = Math.max(sticker.width, paint.measureText(sticker.text) / 2);
        float halfH = (metrics.descent - metrics.ascent) / 2;
        RectF bounds = new RectF(sticker.rect.left - halfW, sticker.rect.top - halfH,
                sticker.rect.left + halfW, sticker.rect.top + halfH);
        Matrix rotate = new Matrix();
        rotate.setRotate(-sticker.turns * 90f, sticker.rect.left, sticker.rect.top);
        rotate.mapRect(bounds);
        matrix.mapRect(bounds);
        float padding = 9 * getResources().getDisplayMetrics().density;
        bounds.inset(-padding, -padding);
        return bounds;
    }

    private void drawStickerSelection(Canvas canvas) {
        Edit sticker = selectedSticker();
        if (sticker == null) return;
        RectF bounds = stickerBounds(sticker);
        float density = getResources().getDisplayMetrics().density;
        paint.setColor(selectionColor);
        paint.setStyle(Paint.Style.STROKE);
        paint.setStrokeWidth(2 * density);
        canvas.drawRoundRect(bounds, 6 * density, 6 * density, paint);
        paint.setStyle(Paint.Style.FILL);
        PointF remove = stickerRemoveButton(bounds);
        canvas.drawCircle(remove.x, remove.y, 11 * density, paint);
        if (closeIcon != null) {
            closeIcon.setTint(stickerActionColor);
            int radius = Math.round(8 * density);
            int x = Math.round(remove.x), y = Math.round(remove.y);
            closeIcon.setBounds(x - radius, y - radius, x + radius, y + radius);
            closeIcon.draw(canvas);
        }
    }

    private PointF stickerRemoveButton(RectF bounds) {
        float edge = 14 * getResources().getDisplayMetrics().density;
        return new PointF(clamp(bounds.left, edge, Math.max(edge, getWidth() - edge)),
                clamp(bounds.top, edge, Math.max(edge, getHeight() - edge)));
    }

    private void clearStickerGesture() {
        if (dragSticker != null && stickerMoved) stickerPreview = typingSticker ? dragSticker : null;
        dragSticker = null;
        stickerMoved = false;
        removeStickerOnUp = false;
    }

    private void handleStickerTouch(MotionEvent event, float x, float y) {
        float viewX = event.getX(), viewY = event.getY();
        float density = getResources().getDisplayMetrics().density;
        switch (event.getActionMasked()) {
            case MotionEvent.ACTION_DOWN -> {
                Edit current = selectedSticker();
                if (current != null) {
                    RectF bounds = stickerBounds(current);
                    PointF remove = stickerRemoveButton(bounds);
                    if (Math.hypot(viewX - remove.x, viewY - remove.y) <= 19 * density) {
                        removeStickerOnUp = true;
                        return;
                    }
                    if (bounds.contains(viewX, viewY)) dragSticker = current;
                }
                if (dragSticker == null && !typingSticker) {
                    for (Edit sticker : stickers.values()) {
                        if (sticker.text != null && stickerBounds(sticker).contains(viewX, viewY)) {
                            dragSticker = sticker;
                        }
                    }
                }
                if (dragSticker != null) {
                    selectSticker(dragSticker.stickerId);
                    dragImageX = x;
                    dragImageY = y;
                }
            }
            case MotionEvent.ACTION_MOVE -> {
                if (dragSticker != null && (stickerMoved ||
                        Math.hypot(viewX - lastX, viewY - lastY) >= ViewConfiguration.get(getContext()).getScaledTouchSlop())) {
                    stickerMoved = true;
                    float cx = clamp(dragSticker.rect.left + x - dragImageX, crop.left, crop.right);
                    float cy = clamp(dragSticker.rect.top + y - dragImageY, crop.top, crop.bottom);
                    stickerPreview = reviseSticker(dragSticker, stickerPoint(cx, cy),
                            dragSticker.width, dragSticker.color, dragSticker.text);
                }
            }
            case MotionEvent.ACTION_UP -> {
                if (removeStickerOnUp) {
                    Edit sticker = selectedSticker();
                    PointF remove = sticker == null ? null : stickerRemoveButton(stickerBounds(sticker));
                    if (remove != null && Math.hypot(viewX - remove.x, viewY - remove.y) <= 19 * density) {
                        typingSticker = false;
                        stickerPreview = null;
                        if (stickers.containsKey(sticker.stickerId)) {
                            commit(reviseSticker(sticker, sticker.rect, sticker.width, sticker.color, null));
                        }
                        selectSticker(0);
                        textRequested.accept(null);
                    }
                } else if (stickerMoved) {
                    commitStickerStyle();
                    tappedSticker = 0;
                } else if (dragSticker != null && !typingSticker) {
                    long now = event.getEventTime();
                    if (tappedSticker == dragSticker.stickerId &&
                            now - stickerTapTime <= ViewConfiguration.getDoubleTapTimeout()) {
                        stickerPreview = dragSticker;
                        typingSticker = true;
                        textRequested.accept(dragSticker.text);
                        tappedSticker = 0;
                    } else {
                        tappedSticker = dragSticker.stickerId;
                        stickerTapTime = now;
                    }
                } else if (!typingSticker) {
                    selectSticker(0);
                }
                dragSticker = null;
                stickerMoved = false;
                removeStickerOnUp = false;
            }
            case MotionEvent.ACTION_CANCEL -> clearStickerGesture();
            default -> { }
        }
    }

    List<PaddleOcr.Line> toImageCoordinates(List<PaddleOcr.Line> result) {
        Matrix inverse = new Matrix();
        outputMatrix.invert(inverse);
        List<PaddleOcr.Line> mapped = new ArrayList<>(result.size());
        for (PaddleOcr.Line line : result) {
            RectF rect = new RectF(line.bounds());
            inverse.mapRect(rect);
            mapped.add(new PaddleOcr.Line(line.text(), rect));
        }
        return mapped;
    }

    @Override public boolean onTouchEvent(MotionEvent event) {
        if (image == null) return false;
        int action = event.getActionMasked();
        if (tool == Tool.CROP) return onCropTouch(event);
        if (tool == Tool.OCR && onSelectionHandleTouch(event)) return true;
        if (action == MotionEvent.ACTION_DOWN) multiTouch = false;
        if (action == MotionEvent.ACTION_POINTER_DOWN) {
            multiTouch = true;
            pending = null;
            clearStickerGesture();
            invalidate();
        }
        pinch.onTouchEvent(event);
        if (tool == Tool.IDLE || tool == Tool.OCR) previewGestures.onTouchEvent(event);
        if (multiTouch) return true;
        updateMatrix();
        Matrix inverse = new Matrix();
        matrix.invert(inverse);
        float[] point = {event.getX(), event.getY()};
        inverse.mapPoints(point);
        float x = Math.max(crop.left, Math.min(crop.right, point[0]));
        float y = Math.max(crop.top, Math.min(crop.bottom, point[1]));
        if (tool == Tool.TEXT) {
            if (action == MotionEvent.ACTION_DOWN) {
                lastX = event.getX();
                lastY = event.getY();
            }
            handleStickerTouch(event, point[0], point[1]);
            if (action == MotionEvent.ACTION_UP) performClick();
            invalidate();
            return true;
        }
        switch (event.getActionMasked()) {
            case MotionEvent.ACTION_DOWN -> {
                lastX = event.getX();
                lastY = event.getY();
                if ((tool == Tool.PEN || tool == Tool.HIGHLIGHTER) && crop.contains(point[0], point[1])) {
                    Path path = new Path();
                    path.moveTo(x, y);
                    path.lineTo(x + 0.01f, y);
                    boolean highlighter = tool == Tool.HIGHLIGHTER;
                    boolean mosaic = tool == Tool.PEN && mosaicInk;
                    Tool editTool = mosaic ? Tool.MOSAIC : highlighter ? Tool.HIGHLIGHTER : Tool.PEN;
                    int color = mosaic ? MOSAIC_BLOCK_SIZE : highlighter ? highlightInk : ink;
                    float width = highlighter ? highlighterWidth : penWidth;
                    pending = new Edit(editTool, null, path, width / scale, color, null);
                }
            }
            case MotionEvent.ACTION_MOVE -> {
                if (pending != null && pending.path != null) {
                    pending.path.lineTo(x, y);
                } else if (tool == Tool.IDLE || tool == Tool.OCR) {
                    panX += event.getX() - lastX;
                    panY += event.getY() - lastY;
                    lastX = event.getX();
                    lastY = event.getY();
                    clampPan();
                    if (selectionMode != null) selectionMode.invalidateContentRect();
                }
            }
            case MotionEvent.ACTION_UP -> {
                if (pending != null && (pending.rect == null
                        || (pending.rect.width() >= 2 && pending.rect.height() >= 2))) {
                    commit(pending);
                }
                pending = null;
                performClick();
            }
            case MotionEvent.ACTION_CANCEL -> pending = null;
            default -> { }
        }
        invalidate();
        return true;
    }

    private boolean onCropTouch(MotionEvent event) {
        updateMatrix();
        Matrix inverse = new Matrix();
        matrix.invert(inverse);
        float[] point = {event.getX(), event.getY()};
        inverse.mapPoints(point);
        float touchRadius = 38 * getResources().getDisplayMetrics().density / scale;
        switch (event.getActionMasked()) {
            case MotionEvent.ACTION_DOWN -> {
                cropHandle = -1;
                double nearest = touchRadius;
                for (int i = 0; i < 4; i++) {
                    float x = (i & 1) == 0 ? cropDraft.left : cropDraft.right;
                    float y = (i & 2) == 0 ? cropDraft.top : cropDraft.bottom;
                    double distance = Math.hypot(x - point[0], y - point[1]);
                    if (distance <= nearest) {
                        nearest = distance;
                        cropHandle = i;
                        handleOffsetCropX = x - point[0];
                        handleOffsetCropY = y - point[1];
                    }
                }
                if (cropHandle < 0) {
                    float edgeRadius = touchRadius * 0.85f;
                    if (point[1] >= cropDraft.top && point[1] <= cropDraft.bottom) {
                        float dl = Math.abs(point[0] - cropDraft.left);
                        float dr = Math.abs(point[0] - cropDraft.right);
                        if (dl <= edgeRadius && dl <= dr) {
                            cropHandle = 4;
                            handleOffsetCropX = cropDraft.left - point[0];
                        } else if (dr <= edgeRadius) {
                            cropHandle = 5;
                            handleOffsetCropX = cropDraft.right - point[0];
                        }
                    }
                    if (cropHandle < 0 && point[0] >= cropDraft.left && point[0] <= cropDraft.right) {
                        float dt = Math.abs(point[1] - cropDraft.top);
                        float db = Math.abs(point[1] - cropDraft.bottom);
                        if (dt <= edgeRadius && dt <= db) {
                            cropHandle = 6;
                            handleOffsetCropY = cropDraft.top - point[1];
                        } else if (db <= edgeRadius) {
                            cropHandle = 7;
                            handleOffsetCropY = cropDraft.bottom - point[1];
                        }
                    }
                }
            }
            case MotionEvent.ACTION_MOVE -> {
                if (cropHandle < 0) return true;
                float minEdge = touchRadius / 2;
                if (cropHandle < 4) {
                    boolean right = (cropHandle & 1) != 0, bottom = (cropHandle & 2) != 0;
                    float ax = right ? cropDraft.left : cropDraft.right;
                    float ay = bottom ? cropDraft.top : cropDraft.bottom;
                    float maxW = right ? crop.right - ax : ax - crop.left;
                    float maxH = bottom ? crop.bottom - ay : ay - crop.top;
                    float minW = Math.min(maxW, minEdge), minH = Math.min(maxH, minEdge);
                    float w = clamp((point[0] + handleOffsetCropX - ax) * (right ? 1 : -1), minW, maxW);
                    float h = clamp((point[1] + handleOffsetCropY - ay) * (bottom ? 1 : -1), minH, maxH);
                    cropDraft.set(right ? ax : ax - w, bottom ? ay : ay - h,
                            right ? ax + w : ax, bottom ? ay + h : ay);
                } else if (cropHandle == 4) {
                    float maxLeft = Math.max(crop.left, cropDraft.right - Math.min(cropDraft.right - crop.left, minEdge));
                    cropDraft.left = clamp(point[0] + handleOffsetCropX, crop.left, maxLeft);
                } else if (cropHandle == 5) {
                    float minRight = Math.min(crop.right, cropDraft.left + Math.min(crop.right - cropDraft.left, minEdge));
                    cropDraft.right = clamp(point[0] + handleOffsetCropX, minRight, crop.right);
                } else if (cropHandle == 6) {
                    float maxTop = Math.max(crop.top, cropDraft.bottom - Math.min(cropDraft.bottom - crop.top, minEdge));
                    cropDraft.top = clamp(point[1] + handleOffsetCropY, crop.top, maxTop);
                } else if (cropHandle == 7) {
                    float minBottom = Math.min(crop.bottom, cropDraft.top + Math.min(crop.bottom - cropDraft.top, minEdge));
                    cropDraft.bottom = clamp(point[1] + handleOffsetCropY, minBottom, crop.bottom);
                }
                invalidate();
            }
            case MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL,
                    MotionEvent.ACTION_POINTER_DOWN -> cropHandle = -1;
            default -> { }
        }
        return true;
    }

    private static float clamp(float value, float min, float max) {
        return Math.max(min, Math.min(max, value));
    }

    @Override public boolean performClick() { return super.performClick(); }
}
