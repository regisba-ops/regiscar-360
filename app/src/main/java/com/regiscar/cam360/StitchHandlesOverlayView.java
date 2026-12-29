package com.regiscar.cam360;

import android.content.Context;
import android.graphics.Bitmap;
import android.graphics.BitmapFactory;
import android.graphics.Canvas;
import android.graphics.Color;
import android.graphics.DashPathEffect;
import android.graphics.Paint;
import android.graphics.Path;
import android.graphics.RectF;
import android.view.MotionEvent;
import android.view.View;

import java.util.Locale;

/**
 * Interactive 2D touch overlay sitting 1:1 over StitchCalibGlView.
 * Renders the car footprint at center plus the 4 edges and 4 draggable corner handles
 * (and 4 draggable edge midpoints!) for each visible camera (Front=Cyan, Left=Green, Rear=Amber, Right=Magenta).
 */
public class StitchHandlesOverlayView extends View {

    public interface HandleListener {
        void onSelectionChanged(int camIdx, int cornerIdx);
        void onQuadMoved(int camIdx, int cornerIdx, boolean finished);
    }

    public static final int[] CAM_COLORS = new int[]{
            Color.parseColor("#00D4FF"), // Front = Cyan
            Color.parseColor("#FF9500"), // Rear  = Amber
            Color.parseColor("#2EE59D"), // Left  = Neon Green
            Color.parseColor("#E040FB")  // Right = Magenta
    };

    private static final String[] CAM_PREFIX = new String[]{"F", "T", "E", "D"};

    private StitchConfig config;
    private HandleListener listener;
    private int selectedCam = StitchConfig.CAM_FRONT;
    private int selectedCorner = 0;

    // Drag state: dragMode 0=none, 1=single corner, 2=whole edge (2 adjacent corners)
    private int dragMode = 0;
    private int dragCam = -1;
    private int dragIndex = -1; // corner 0..3 or edge 0..3 (edge i connects corner i -> (i+1)%4)
    private float dragStartWorldX, dragStartWorldY;
    private float dragOrigX0, dragOrigY0, dragOrigX1, dragOrigY1;

    private final Paint edgePaint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint edgeDimPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint handleFillPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint handleStrokePaint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint textPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint pillBgPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint carFillPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint carStrokePaint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint bmpPaint = new Paint(Paint.ANTI_ALIAS_FLAG | Paint.FILTER_BITMAP_FLAG);
    private final Path tmpPath = new Path();
    private final RectF tmpRect = new RectF();
    private Bitmap fitTopBmp;
    private String currentPaintColorId = RealisticCarRecolorer.COLOR_ORIGINAL;
    private String currentRealisticSetId = "fit2007";
    private boolean showRealisticTopCar = true;

    public StitchHandlesOverlayView(Context context) {
        super(context);
        float d = getResources().getDisplayMetrics().density;

        edgePaint.setStyle(Paint.Style.STROKE);
        edgePaint.setStrokeWidth(2.6f * d);

        edgeDimPaint.setStyle(Paint.Style.STROKE);
        edgeDimPaint.setStrokeWidth(1.8f * d);
        edgeDimPaint.setPathEffect(new DashPathEffect(new float[]{8f * d, 5f * d}, 0f));

        handleFillPaint.setStyle(Paint.Style.FILL);
        handleStrokePaint.setStyle(Paint.Style.STROKE);
        handleStrokePaint.setStrokeWidth(2.4f * d);

        textPaint.setTextSize(11f * d);
        textPaint.setFakeBoldText(true);
        textPaint.setTextAlign(Paint.Align.CENTER);

        pillBgPaint.setStyle(Paint.Style.FILL);
        pillBgPaint.setColor(Color.parseColor("#E60A0E14"));

        carFillPaint.setStyle(Paint.Style.FILL);
        carFillPaint.setColor(Color.parseColor("#88111A26"));
        carStrokePaint.setStyle(Paint.Style.STROKE);
        carStrokePaint.setStrokeWidth(2.0f * d);
        carStrokePaint.setColor(Color.parseColor("#CCFFFFFF"));
        reloadTopCarBitmap(RealisticCarRecolorer.COLOR_ORIGINAL);
    }

    public void setRealisticCarSetId(String setId) {
        String next = (setId == null || setId.isEmpty()) ? "fit2007" : setId;
        if (next.equals(currentRealisticSetId) && fitTopBmp != null && !fitTopBmp.isRecycled()) {
            return;
        }
        currentRealisticSetId = next;
        reloadTopCarBitmap(currentPaintColorId);
        invalidate();
    }

    public void setPaintColorId(String colorId) {
        String next = (colorId == null || colorId.isEmpty()) ? RealisticCarRecolorer.COLOR_ORIGINAL : colorId;
        if (next.equalsIgnoreCase(currentPaintColorId) && fitTopBmp != null && !fitTopBmp.isRecycled()) {
            return;
        }
        reloadTopCarBitmap(next);
        invalidate();
    }

    private void reloadTopCarBitmap(String colorId) {
        currentPaintColorId = colorId;
        try {
            BitmapFactory.Options opts = new BitmapFactory.Options();
            opts.inMutable = true;
            opts.inPreferredConfig = Bitmap.Config.ARGB_8888;
            Bitmap bmp = null;
            if (currentRealisticSetId != null && currentRealisticSetId.startsWith("custom:")) {
                String dir = currentRealisticSetId.substring("custom:".length());
                java.io.File fPng = new java.io.File(dir, "top.png");
                java.io.File fWebp = new java.io.File(dir, "top.webp");
                java.io.File target = fPng.exists() ? fPng : (fWebp.exists() ? fWebp : null);
                if (target != null) {
                    bmp = BitmapFactory.decodeFile(target.getAbsolutePath(), opts);
                }
            }
            if (bmp == null) {
                int resId = "tucson2018".equals(currentRealisticSetId) ? R.drawable.tucson2018_top : R.drawable.fit2007_top;
                bmp = BitmapFactory.decodeResource(getResources(), resId, opts);
            }
            if (bmp != null) {
                if (!bmp.isMutable()) {
                    Bitmap mut = bmp.copy(Bitmap.Config.ARGB_8888, true);
                    bmp.recycle();
                    bmp = mut;
                }
                RealisticCarRecolorer.recolorSpriteInPlace(bmp, colorId);
                if (fitTopBmp != null && !fitTopBmp.isRecycled()) fitTopBmp.recycle();
                fitTopBmp = bmp;
            }
        } catch (Exception ignored) {}
    }

    public void setShowRealisticTopCar(boolean show) {
        this.showRealisticTopCar = show;
        invalidate();
    }

    public void setConfig(StitchConfig cfg) {
        this.config = cfg;
        invalidate();
    }

    public void setListener(HandleListener l) {
        this.listener = l;
    }

    public void setSelection(int cam, int corner) {
        this.selectedCam = Math.max(0, Math.min(3, cam));
        this.selectedCorner = Math.max(0, Math.min(3, corner));
        invalidate();
    }

    public int getSelectedCam() {
        return selectedCam;
    }

    public int getSelectedCorner() {
        return selectedCorner;
    }

    private float getSpanY() {
        return StitchConfig.CALIB_WORLD_SPAN;
    }

    private float getSpanX() {
        int w = Math.max(1, getWidth());
        int h = Math.max(1, getHeight());
        return getSpanY() * (w / (float) h);
    }

    private float wxToSx(float wx) {
        return (wx / getSpanX() * 0.5f + 0.5f) * getWidth();
    }

    private float wyToSy(float wy) {
        return (-wy / getSpanY() * 0.5f + 0.5f) * getHeight();
    }

    private float sxToWx(float sx) {
        return ((sx / Math.max(1f, getWidth())) * 2f - 1f) * getSpanX();
    }

    private float syToWy(float sy) {
        return -(((sy / Math.max(1f, getHeight())) * 2f - 1f) * getSpanY());
    }

    @Override
    protected void onDraw(Canvas canvas) {
        super.onDraw(canvas);
        if (config == null || getWidth() <= 0 || getHeight() <= 0) return;

        float d = getResources().getDisplayMetrics().density;

        // 1. Draw subtle reference car silhouette in the center (X in [-0.88, +0.88], Y in [-1.95, +1.95])
        drawCarReferenceFootprint(canvas, d);

        if (!config.calibShowHandles) return;

        // 2. Draw non-selected visible cameras first, then selected camera on top!
        for (int pass = 0; pass < 2; pass++) {
            for (int c = 0; c < 4; c++) {
                boolean visible = (config.calibCamMask & (1 << c)) != 0;
                if (!visible) continue;
                boolean isSelCam = (c == selectedCam);
                if ((pass == 0 && isSelCam) || (pass == 1 && !isSelCam)) continue;
                drawCameraQuadAndHandles(canvas, c, isSelCam, d);
            }
        }
    }

    private void drawCarReferenceFootprint(Canvas canvas, float d) {
        float left = wxToSx(-0.96f);
        float right = wxToSx(0.96f);
        float top = wyToSy(2.02f);
        float bottom = wyToSy(-2.02f);
        tmpRect.set(left, top, right, bottom);

        if (showRealisticTopCar && config != null && config.useRealisticCar && fitTopBmp != null) {
            bmpPaint.setAlpha(235);
            canvas.drawBitmap(fitTopBmp, null, tmpRect, bmpPaint);
            return;
        }

        float r = 16f * d;
        canvas.drawRoundRect(tmpRect, r, r, carFillPaint);
        canvas.drawRoundRect(tmpRect, r, r, carStrokePaint);

        // Side mirrors (reference for Left/Right camera mounting points!)
        float my = wyToSy(0.55f);
        handleFillPaint.setColor(Color.parseColor("#DDFFFFFF"));
        canvas.drawRect(left - 7f * d, my - 4f * d, left, my + 4f * d, handleFillPaint);
        canvas.drawRect(right, my - 4f * d, right + 7f * d, my + 4f * d, handleFillPaint);

        // Front windshield + direction label
        textPaint.setColor(Color.parseColor("#E6FFFFFF"));
        textPaint.setTextSize(10f * d);
        canvas.drawText("⬆ FRENTE", (left + right) * 0.5f, top + 18f * d, textPaint);
        textPaint.setColor(Color.parseColor("#88FFFFFF"));
        textPaint.setTextSize(9f * d);
        canvas.drawText("CARRO (0,0)", (left + right) * 0.5f, (top + bottom) * 0.5f + 3f * d, textPaint);
        canvas.drawText("TRASEIRA", (left + right) * 0.5f, bottom - 8f * d, textPaint);
    }

    private void drawCameraQuadAndHandles(Canvas canvas, int cam, boolean isSelCam, float d) {
        float[] q = config.camQuads[cam];
        int col = CAM_COLORS[cam];

        float[] sx = new float[4];
        float[] sy = new float[4];
        for (int i = 0; i < 4; i++) {
            sx[i] = wxToSx(q[i * 2]);
            sy[i] = wyToSy(q[i * 2 + 1]);
        }

        // Draw 4 edges
        tmpPath.reset();
        tmpPath.moveTo(sx[0], sy[0]);
        tmpPath.lineTo(sx[1], sy[1]);
        tmpPath.lineTo(sx[2], sy[2]);
        tmpPath.lineTo(sx[3], sy[3]);
        tmpPath.close();

        Paint ep = isSelCam ? edgePaint : edgeDimPaint;
        ep.setColor(isSelCam ? col : Color.argb(175, Color.red(col), Color.green(col), Color.blue(col)));
        canvas.drawPath(tmpPath, ep);

        // Draw 4 edge midpoint drag-diamonds on selected camera (lets user move a whole edge!)
        if (isSelCam) {
            float mr = 6.5f * d;
            for (int e = 0; e < 4; e++) {
                int next = (e + 1) & 3;
                float mx = (sx[e] + sx[next]) * 0.5f;
                float my = (sy[e] + sy[next]) * 0.5f;
                boolean activeEdge = (dragMode == 2 && dragCam == cam && dragIndex == e);
                tmpPath.reset();
                tmpPath.moveTo(mx, my - mr);
                tmpPath.lineTo(mx + mr, my);
                tmpPath.lineTo(mx, my + mr);
                tmpPath.lineTo(mx - mr, my);
                tmpPath.close();
                handleFillPaint.setColor(activeEdge ? Color.YELLOW : Color.parseColor("#CC0A0E14"));
                handleStrokePaint.setColor(activeEdge ? Color.WHITE : col);
                canvas.drawPath(tmpPath, handleFillPaint);
                canvas.drawPath(tmpPath, handleStrokePaint);
            }
        }

        // Draw 4 corner handles
        for (int i = 0; i < 4; i++) {
            boolean isSelCorner = (isSelCam && i == selectedCorner);
            float radius = isSelCorner ? (17f * d) : (isSelCam ? 13.5f * d : 11f * d);

            if (isSelCorner) {
                handleStrokePaint.setColor(Color.WHITE);
                handleFillPaint.setColor(col);
                canvas.drawCircle(sx[i], sy[i], radius + 3.5f * d, handleStrokePaint);
            } else {
                handleFillPaint.setColor(isSelCam ? Color.parseColor("#E6101824") : Color.parseColor("#B0101824"));
                handleStrokePaint.setColor(col);
            }

            canvas.drawCircle(sx[i], sy[i], radius, handleFillPaint);
            canvas.drawCircle(sx[i], sy[i], radius, handleStrokePaint);

            textPaint.setTextSize((isSelCorner ? 11.5f : 10f) * d);
            textPaint.setColor(isSelCorner ? Color.parseColor("#0A0E14") : Color.WHITE);
            canvas.drawText(CAM_PREFIX[cam] + i, sx[i], sy[i] + 4f * d, textPaint);

            // Show live (X, Y) tooltip pill next to the active corner!
            if (isSelCorner) {
                String coord = String.format(Locale.US, "%s%d (%.2f, %.2f)", CAM_PREFIX[cam], i, q[i * 2], q[i * 2 + 1]);
                textPaint.setTextSize(10f * d);
                float tw = textPaint.measureText(coord) + 14f * d;
                float th = 20f * d;
                float px = Math.max(tw * 0.5f + 4f * d, Math.min(getWidth() - tw * 0.5f - 4f * d, sx[i]));
                float py = sy[i] - radius - 14f * d;
                if (py < th) py = sy[i] + radius + 16f * d;
                tmpRect.set(px - tw * 0.5f, py - th * 0.5f, px + tw * 0.5f, py + th * 0.5f);
                canvas.drawRoundRect(tmpRect, 6f * d, 6f * d, pillBgPaint);
                handleStrokePaint.setColor(col);
                canvas.drawRoundRect(tmpRect, 6f * d, 6f * d, handleStrokePaint);
                textPaint.setColor(col);
                canvas.drawText(coord, px, py + 3.5f * d, textPaint);
            }
        }
    }

    @Override
    public boolean onTouchEvent(MotionEvent e) {
        if (config == null || !config.calibShowHandles) return false;
        float d = getResources().getDisplayMetrics().density;
        float tx = e.getX();
        float ty = e.getY();

        switch (e.getActionMasked()) {
            case MotionEvent.ACTION_DOWN:
                dragMode = 0;
                dragCam = -1;
                dragIndex = -1;

                // 1. Check corners of currently selected camera first (generous 40dp touch target)
                int hit = findNearestCorner(selectedCam, tx, ty, 40f * d);
                if (hit >= 0) {
                    dragMode = 1;
                    dragCam = selectedCam;
                    dragIndex = hit;
                    selectedCorner = hit;
                    if (listener != null) listener.onSelectionChanged(selectedCam, selectedCorner);
                    invalidate();
                    return true;
                }

                // 2. Check edge midpoints of selected camera (28dp touch target -> moves whole edge!)
                int edgeHit = findNearestEdgeMidpoint(selectedCam, tx, ty, 28f * d);
                if (edgeHit >= 0) {
                    dragMode = 2;
                    dragCam = selectedCam;
                    dragIndex = edgeHit;
                    dragStartWorldX = sxToWx(tx);
                    dragStartWorldY = syToWy(ty);
                    int nIdx = (edgeHit + 1) & 3;
                    float[] q = config.camQuads[selectedCam];
                    dragOrigX0 = q[edgeHit * 2];
                    dragOrigY0 = q[edgeHit * 2 + 1];
                    dragOrigX1 = q[nIdx * 2];
                    dragOrigY1 = q[nIdx * 2 + 1];
                    invalidate();
                    return true;
                }

                // 3. Check corners of any other visible camera (lets user switch camera directly by touching its handle!)
                for (int c = 0; c < 4; c++) {
                    if (c == selectedCam) continue;
                    if ((config.calibCamMask & (1 << c)) == 0) continue;
                    int otherHit = findNearestCorner(c, tx, ty, 36f * d);
                    if (otherHit >= 0) {
                        selectedCam = c;
                        selectedCorner = otherHit;
                        dragMode = 1;
                        dragCam = c;
                        dragIndex = otherHit;
                        if (listener != null) listener.onSelectionChanged(selectedCam, selectedCorner);
                        invalidate();
                        return true;
                    }
                }
                return true;

            case MotionEvent.ACTION_MOVE:
                if (dragMode == 1 && dragCam >= 0 && dragIndex >= 0) {
                    float wx = StitchConfig.clampCoord(sxToWx(tx));
                    float wy = StitchConfig.clampCoord(syToWy(ty));
                    config.camQuads[dragCam][dragIndex * 2] = wx;
                    config.camQuads[dragCam][dragIndex * 2 + 1] = wy;
                    invalidate();
                    if (listener != null) listener.onQuadMoved(dragCam, dragIndex, false);
                } else if (dragMode == 2 && dragCam >= 0 && dragIndex >= 0) {
                    float dx = sxToWx(tx) - dragStartWorldX;
                    float dy = syToWy(ty) - dragStartWorldY;
                    int nIdx = (dragIndex + 1) & 3;
                    float[] q = config.camQuads[dragCam];
                    q[dragIndex * 2] = StitchConfig.clampCoord(dragOrigX0 + dx);
                    q[dragIndex * 2 + 1] = StitchConfig.clampCoord(dragOrigY0 + dy);
                    q[nIdx * 2] = StitchConfig.clampCoord(dragOrigX1 + dx);
                    q[nIdx * 2 + 1] = StitchConfig.clampCoord(dragOrigY1 + dy);
                    invalidate();
                    if (listener != null) listener.onQuadMoved(dragCam, selectedCorner, false);
                }
                return true;

            case MotionEvent.ACTION_UP:
            case MotionEvent.ACTION_CANCEL:
                if (dragMode != 0 && dragCam >= 0) {
                    int c = dragCam;
                    dragMode = 0;
                    dragCam = -1;
                    dragIndex = -1;
                    invalidate();
                    if (listener != null) listener.onQuadMoved(c, selectedCorner, true);
                }
                return true;
        }
        return super.onTouchEvent(e);
    }

    private int findNearestCorner(int cam, float tx, float ty, float maxDistPx) {
        if ((config.calibCamMask & (1 << cam)) == 0) return -1;
        float[] q = config.camQuads[cam];
        int best = -1;
        float bestD2 = maxDistPx * maxDistPx;
        for (int i = 0; i < 4; i++) {
            float dx = wxToSx(q[i * 2]) - tx;
            float dy = wyToSy(q[i * 2 + 1]) - ty;
            float d2 = dx * dx + dy * dy;
            if (d2 <= bestD2) {
                bestD2 = d2;
                best = i;
            }
        }
        return best;
    }

    private int findNearestEdgeMidpoint(int cam, float tx, float ty, float maxDistPx) {
        if ((config.calibCamMask & (1 << cam)) == 0) return -1;
        float[] q = config.camQuads[cam];
        int best = -1;
        float bestD2 = maxDistPx * maxDistPx;
        for (int e = 0; e < 4; e++) {
            int n = (e + 1) & 3;
            float mx = (wxToSx(q[e * 2]) + wxToSx(q[n * 2])) * 0.5f;
            float my = (wyToSy(q[e * 2 + 1]) + wyToSy(q[n * 2 + 1])) * 0.5f;
            float dx = mx - tx;
            float dy = my - ty;
            float d2 = dx * dx + dy * dy;
            if (d2 <= bestD2) {
                bestD2 = d2;
                best = e;
            }
        }
        return best;
    }

    @Override
    protected void onDetachedFromWindow() {
        super.onDetachedFromWindow();
        if (fitTopBmp != null && !fitTopBmp.isRecycled()) {
            fitTopBmp.recycle();
            fitTopBmp = null;
        }
    }
}
