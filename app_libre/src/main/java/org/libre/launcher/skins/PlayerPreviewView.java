package org.libre.launcher.skins;

import android.content.Context;
import android.graphics.Bitmap;
import android.graphics.Canvas;
import android.graphics.Paint;
import android.graphics.Rect;
import android.os.SystemClock;
import android.util.AttributeSet;
import android.view.MotionEvent;
import android.view.View;

import androidx.annotation.NonNull;
import androidx.annotation.Nullable;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;

/**
 * Software 3D player preview renderer with a real per-pixel Z-buffer.
 * Handles head, torso, classic/slim arms, legs, outer overlay layers, and cape
 * with zero bleed-through or draw-order clipping at any 360-degree angle.
 */
public class PlayerPreviewView extends View {
    private static final int F_FRONT = 0;  // +z
    private static final int F_BACK = 1;   // -z
    private static final int F_RIGHT = 2;  // -x
    private static final int F_LEFT = 3;   // +x
    private static final int F_TOP = 4;    // +y
    private static final int F_BOTTOM = 5; // -y

    private static final float CAPE_TILT_DEGREES = 10f;
    private static final float AUTO_ROTATE_DEGREES_PER_SECOND = 28f;
    private static final float MODEL_CENTER_Y = 16f;
    private static final float MODEL_FIT_HEIGHT = 36f;
    private static final float MODEL_FIT_WIDTH = 24f;
    private static final int MAX_BUF_W = 240;
    private static final int MAX_BUF_H = 340;

    private static final class Part {
        final boolean cape;
        final float overlayZBias;
        final float[][] baseFaces = new float[6][12];
        final float[][] overlayFaces = new float[6][12];
        final Rect[] baseRects = new Rect[6];
        final Rect[] overlayRects = new Rect[6];
        boolean hasOverlay;
        Part(boolean cape, float overlayZBias) {
            this.cape = cape;
            this.overlayZBias = overlayZBias;
        }
    }

    private final List<Part> mParts = new ArrayList<>();

    private Bitmap mSkin;
    private int[] mSkinPixels;
    private int mSkinW, mSkinH;
    private boolean mSlim;

    private Bitmap mCape;
    private int[] mCapePixels;
    private int mCapeW, mCapeH;
    private boolean mModelDirty = true;

    private Bitmap mFrameBitmap;
    private int[] mPixels;
    private float[] mZBuffer;
    private int mBufW, mBufH;

    private float mYaw = 25f;
    private float mPitch = 12f;
    private float mLastTouchX, mLastTouchY;
    private boolean mDragging;
    private long mLastFrameTime;

    private final Paint mPaint = new Paint();
    private final Rect mSrcRect = new Rect();
    private final Rect mDstRect = new Rect();
    private final float[] mView = new float[12]; // 4 corners * (x, y, z)

    public PlayerPreviewView(Context context) {
        super(context);
        init();
    }

    public PlayerPreviewView(Context context, @Nullable AttributeSet attrs) {
        super(context, attrs);
        init();
    }

    public PlayerPreviewView(Context context, @Nullable AttributeSet attrs, int defStyleAttr) {
        super(context, attrs, defStyleAttr);
        init();
    }

    private void init() {
        mPaint.setAntiAlias(false);
        mPaint.setFilterBitmap(false);
        mPaint.setDither(false);
    }

    public void setSkin(@Nullable Bitmap skin, boolean slim) {
        if (skin == null) {
            mSkin = null;
            mSkinPixels = null;
            mSkinW = 0;
            mSkinH = 0;
        } else {
            mSkin = SkinTextures.normalizeSkin(skin);
            mSkinW = mSkin.getWidth();
            mSkinH = mSkin.getHeight();
            mSkinPixels = new int[mSkinW * mSkinH];
            mSkin.getPixels(mSkinPixels, 0, mSkinW, 0, 0, mSkinW, mSkinH);
        }
        mSlim = slim;
        mModelDirty = true;
        invalidate();
    }

    public void setSlim(boolean slim) {
        if (mSlim == slim) return;
        mSlim = slim;
        mModelDirty = true;
        invalidate();
    }

    public void setCape(@Nullable Bitmap cape) {
        if (cape == null) {
            mCape = null;
            mCapePixels = null;
            mCapeW = 0;
            mCapeH = 0;
        } else {
            mCape = SkinTextures.normalizeCape(cape);
            mCapeW = mCape.getWidth();
            mCapeH = mCape.getHeight();
            mCapePixels = new int[mCapeW * mCapeH];
            mCape.getPixels(mCapePixels, 0, mCapeW, 0, 0, mCapeW, mCapeH);
        }
        mModelDirty = true;
        invalidate();
    }

    private void rebuildModel() {
        mModelDirty = false;
        mParts.clear();
        if (mSkin == null) return;
        int s = Math.max(1, mSkinW / 64);
        float armWidth = mSlim ? 3 : 4;

        //                x               y   z   w         h   d  u   v   ou  ov  inflate  overlayZBias
        addBody(s, -4,            24, -4, 8,        8,  8,  0,  0, 32,  0, 0.50f, 0.08f); // head
        addBody(s, -4,            12, -2, 8,        12, 4, 16, 16, 16, 32, 0.28f, 0.06f); // body
        addBody(s, -4 - armWidth, 12, -2, armWidth, 12, 4, 40, 16, 40, 32, 0.25f, 0.04f); // right arm
        addBody(s,  4,            12, -2, armWidth, 12, 4, 32, 48, 48, 48, 0.25f, 0.04f); // left arm
        addBody(s, -4,            0,  -2, 4,        12, 4,  0, 16,  0, 32, 0.24f, 0.02f); // right leg
        addBody(s,  0,            0,  -2, 4,        12, 4, 16, 48,  0, 48, 0.23f, 0.01f); // left leg

        if (mCape != null) addCape(Math.max(1, mCapeW / 64));
    }

    private void addBody(int s, float x, float y, float z, float w, float h, float d,
                         int u, int v, int ou, int ov, float inflate, float overlayZBias) {
        Part part = new Part(false, overlayZBias);
        fillFaces(part.baseFaces, x, y, z, w, h, d, 0);
        fillRects(part.baseRects, s, u, v, (int) w, (int) h, (int) d, false);
        part.hasOverlay = true;
        fillFaces(part.overlayFaces, x, y, z, w, h, d, inflate);
        fillRects(part.overlayRects, s, ou, ov, (int) w, (int) h, (int) d, false);
        mParts.add(part);
    }

    private void addCape(int s) {
        Part part = new Part(true, 0f);
        // Sit cleanly behind torso jacket (z = -2.28) and arm sleeves (z = -2.25)
        float x = -4.5f, y = 8.0f, z = -3.28f, w = 9.0f, h = 15.6f, d = 0.8f;
        fillFaces(part.baseFaces, x, y, z, w, h, d, 0);
        fillRects(part.baseRects, s, 0, 0, 10, 16, 1, true);
        float pivotY = 23.6f, pivotZ = -2.48f;
        tilt(part.baseFaces, pivotY, pivotZ, (float) Math.toRadians(CAPE_TILT_DEGREES));
        mParts.add(part);
    }

    private static void tilt(float[][] faces, float pivotY, float pivotZ, float angle) {
        float cos = (float) Math.cos(angle), sin = (float) Math.sin(angle);
        for (float[] face : faces) {
            for (int i = 0; i < 12; i += 3) {
                float dy = face[i + 1] - pivotY;
                float dz = face[i + 2] - pivotZ;
                face[i + 1] = pivotY + dy * cos - dz * sin;
                face[i + 2] = pivotZ + dy * sin + dz * cos;
            }
        }
    }

    /** Writes 4 corners (TL, TR, BL, BR as viewed from outside) per face. */
    private static void fillFaces(float[][] out, float x, float y, float z, float w, float h, float d, float e) {
        float x0 = x - e, x1 = x + w + e;
        float y0 = y - e, y1 = y + h + e;
        float z0 = z - e, z1 = z + d + e;
        set(out[F_FRONT],  x0, y1, z1,  x1, y1, z1,  x0, y0, z1,  x1, y0, z1);
        set(out[F_BACK],   x1, y1, z0,  x0, y1, z0,  x1, y0, z0,  x0, y0, z0);
        set(out[F_RIGHT],  x0, y1, z0,  x0, y1, z1,  x0, y0, z0,  x0, y0, z1);
        set(out[F_LEFT],   x1, y1, z1,  x1, y1, z0,  x1, y0, z1,  x1, y0, z0);
        set(out[F_TOP],    x0, y1, z0,  x1, y1, z0,  x0, y1, z1,  x1, y1, z1);
        set(out[F_BOTTOM], x0, y0, z1,  x1, y0, z1,  x0, y0, z0,  x1, y0, z0);
    }

    private static void set(float[] dst, float... values) {
        System.arraycopy(values, 0, dst, 0, 12);
    }

    private static void fillRects(Rect[] out, int s, int u, int v, int w, int h, int d, boolean cape) {
        Rect front = rect(s, u + d, v + d, w, h);
        Rect back = rect(s, u + d + w + d, v + d, w, h);
        Rect right = rect(s, u, v + d, d, h);
        Rect left = rect(s, u + d + w, v + d, d, h);
        if (cape) {
            out[F_FRONT] = back; out[F_BACK] = front;
            out[F_RIGHT] = left; out[F_LEFT] = right;
        } else {
            out[F_FRONT] = front; out[F_BACK] = back;
            out[F_RIGHT] = right; out[F_LEFT] = left;
        }
        out[F_TOP] = rect(s, u + d, v, w, d);
        out[F_BOTTOM] = rect(s, u + d + w, v, w, d);
    }

    private static Rect rect(int s, int x, int y, int w, int h) {
        return new Rect(x * s, y * s, (x + w) * s, (y + h) * s);
    }

    private void ensureFramebuffer(int viewW, int viewH) {
        if (viewW <= 0 || viewH <= 0) return;
        float aspect = (float) viewW / (float) viewH;
        int bw, bh;
        if (aspect >= (float) MAX_BUF_W / (float) MAX_BUF_H) {
            bw = Math.min(viewW, MAX_BUF_W);
            bh = Math.max(1, Math.round(bw / aspect));
        } else {
            bh = Math.min(viewH, MAX_BUF_H);
            bw = Math.max(1, Math.round(bh * aspect));
        }
        if (bw != mBufW || bh != mBufH || mFrameBitmap == null) {
            mBufW = bw;
            mBufH = bh;
            mPixels = new int[bw * bh];
            mZBuffer = new float[bw * bh];
            mFrameBitmap = Bitmap.createBitmap(bw, bh, Bitmap.Config.ARGB_8888);
            mSrcRect.set(0, 0, bw, bh);
        }
    }

    @Override
    protected void onDraw(@NonNull Canvas canvas) {
        super.onDraw(canvas);
        if (mModelDirty) rebuildModel();
        if (mSkinPixels == null || mParts.isEmpty()) return;

        int viewW = getWidth();
        int viewH = getHeight();
        ensureFramebuffer(viewW, viewH);
        if (mFrameBitmap == null) return;

        long now = SystemClock.uptimeMillis();
        if (mLastFrameTime != 0 && !mDragging) {
            float dt = Math.min(now - mLastFrameTime, 100) / 1000f;
            mYaw = (mYaw + AUTO_ROTATE_DEGREES_PER_SECOND * dt) % 360f;
        }
        mLastFrameTime = now;

        Arrays.fill(mPixels, 0);
        Arrays.fill(mZBuffer, -Float.MAX_VALUE);

        float yawRad = (float) Math.toRadians(mYaw);
        float pitchRad = (float) Math.toRadians(mPitch);
        float cy = (float) Math.cos(yawRad), sy = (float) Math.sin(yawRad);
        float cp = (float) Math.cos(pitchRad), sp = (float) Math.sin(pitchRad);

        float scale = Math.min(mBufW / MODEL_FIT_WIDTH, mBufH / MODEL_FIT_HEIGHT);
        float originX = mBufW * 0.5f;
        float originY = mBufH * 0.5f;

        // Draw base layers first, then overlays (with deterministic per-part depth bias) so seams never z-fight
        for (Part part : mParts) {
            if (part.cape) {
                if (mCapePixels != null) {
                    rasterizeBox(mCapePixels, mCapeW, mCapeH, part.baseFaces, part.baseRects,
                            cy, sy, cp, sp, scale, originX, originY, 0f);
                }
            } else {
                rasterizeBox(mSkinPixels, mSkinW, mSkinH, part.baseFaces, part.baseRects,
                        cy, sy, cp, sp, scale, originX, originY, 0f);
            }
        }
        for (Part part : mParts) {
            if (!part.cape && part.hasOverlay) {
                rasterizeBox(mSkinPixels, mSkinW, mSkinH, part.overlayFaces, part.overlayRects,
                        cy, sy, cp, sp, scale, originX, originY, part.overlayZBias);
            }
        }

        mFrameBitmap.setPixels(mPixels, 0, mBufW, 0, 0, mBufW, mBufH);
        mDstRect.set(0, 0, viewW, viewH);
        canvas.drawBitmap(mFrameBitmap, mSrcRect, mDstRect, mPaint);
        postInvalidateOnAnimation();
    }

    private static void project(float x, float y, float z, float cy, float sy, float cp, float sp,
                                float scale, float originX, float originY, float[] out, int offset) {
        float y0 = y - MODEL_CENTER_Y;
        float x1 = x * cy + z * sy;
        float z1 = -x * sy + z * cy;
        float y2 = y0 * cp - z1 * sp;
        float z2 = y0 * sp + z1 * cp;
        out[offset] = originX + x1 * scale;
        out[offset + 1] = originY - y2 * scale;
        out[offset + 2] = z2;
    }

    private void rasterizeBox(int[] texPixels, int texW, int texH,
                              float[][] faces, Rect[] rects,
                              float cy, float sy, float cp, float sp,
                              float scale, float originX, float originY,
                              float zBias) {
        for (int f = 0; f < 6; f++) {
            float[] c = faces[f];
            for (int i = 0; i < 4; i++) {
                project(c[i * 3], c[i * 3 + 1], c[i * 3 + 2], cy, sy, cp, sp,
                        scale, originX, originY, mView, i * 3);
            }
            float rx = mView[3] - mView[0], ry = mView[4] - mView[1];
            float dx = mView[6] - mView[0], dy = mView[7] - mView[1];
            float facing = rx * dy - ry * dx;
            if (facing <= 0.05f) continue;

            Rect src = rects[f];
            float u0 = src.left;
            float v0 = src.top;
            float u1 = src.right - 0.001f;
            float v1 = src.bottom - 0.001f;

            // Corners: 0=TL (u0,v0), 1=TR (u1,v0), 2=BL (u0,v1), 3=BR (u1,v1)
            float x0 = mView[0], y0 = mView[1], z0 = mView[2] + zBias;
            float x1 = mView[3], y1 = mView[4], z1 = mView[5] + zBias;
            float x2 = mView[6], y2 = mView[7], z2 = mView[8] + zBias;
            float x3 = mView[9], y3 = mView[10], z3 = mView[11] + zBias;

            rasterizeTri(texPixels, texW, texH,
                    x0, y0, z0, u0, v0,
                    x1, y1, z1, u1, v0,
                    x2, y2, z2, u0, v1, src);
            rasterizeTri(texPixels, texW, texH,
                    x1, y1, z1, u1, v0,
                    x3, y3, z3, u1, v1,
                    x2, y2, z2, u0, v1, src);
        }
    }

    private void rasterizeTri(int[] texPixels, int texW, int texH,
                              float ax, float ay, float az, float au, float av,
                              float bx, float by, float bz, float bu, float bv,
                              float cx, float cy, float cz, float cu, float cv,
                              Rect clampRect) {
        float area = (bx - ax) * (cy - ay) - (by - ay) * (cx - ax);
        if (Math.abs(area) < 0.001f) return;
        float invArea = 1f / area;

        int minX = Math.max(0, (int) Math.floor(Math.min(ax, Math.min(bx, cx))));
        int maxX = Math.min(mBufW - 1, (int) Math.ceil(Math.max(ax, Math.max(bx, cx))));
        int minY = Math.max(0, (int) Math.floor(Math.min(ay, Math.min(by, cy))));
        int maxY = Math.min(mBufH - 1, (int) Math.ceil(Math.max(ay, Math.max(by, cy))));
        if (minX > maxX || minY > maxY) return;

        int rLeft = clampRect.left;
        int rTop = clampRect.top;
        int rRight = clampRect.right - 1;
        int rBottom = clampRect.bottom - 1;

        for (int py = minY; py <= maxY; py++) {
            float fy = py + 0.5f;
            int rowOff = py * mBufW;
            for (int px = minX; px <= maxX; px++) {
                float fx = px + 0.5f;
                float w0 = ((bx - fx) * (cy - fy) - (by - fy) * (cx - fx)) * invArea;
                float w1 = ((cx - fx) * (ay - fy) - (cy - fy) * (ax - fx)) * invArea;
                float w2 = 1f - w0 - w1;
                if (w0 < -1e-5f || w1 < -1e-5f || w2 < -1e-5f) continue;

                float z = w0 * az + w1 * bz + w2 * cz;
                int idx = rowOff + px;
                if (z <= mZBuffer[idx]) continue;

                int tu = (int) (w0 * au + w1 * bu + w2 * cu);
                int tv = (int) (w0 * av + w1 * bv + w2 * cv);
                if (tu < rLeft) tu = rLeft;
                else if (tu > rRight) tu = rRight;
                if (tv < rTop) tv = rTop;
                else if (tv > rBottom) tv = rBottom;
                if (tu < 0 || tv < 0 || tu >= texW || tv >= texH) continue;

                int color = texPixels[tv * texW + tu];
                if ((color >>> 24) == 0) continue; // skip fully transparent texels without writing depth

                mZBuffer[idx] = z;
                mPixels[idx] = color;
            }
        }
    }

    @Override
    public boolean onTouchEvent(MotionEvent event) {
        switch (event.getActionMasked()) {
            case MotionEvent.ACTION_DOWN:
                getParent().requestDisallowInterceptTouchEvent(true);
                mDragging = true;
                mLastTouchX = event.getX();
                mLastTouchY = event.getY();
                return true;
            case MotionEvent.ACTION_MOVE:
                mYaw += (event.getX() - mLastTouchX) * 0.6f;
                mPitch = Math.max(-30f, Math.min(45f, mPitch + (event.getY() - mLastTouchY) * 0.3f));
                mLastTouchX = event.getX();
                mLastTouchY = event.getY();
                invalidate();
                return true;
            case MotionEvent.ACTION_UP:
            case MotionEvent.ACTION_CANCEL:
                mDragging = false;
                mLastFrameTime = SystemClock.uptimeMillis();
                invalidate();
                return true;
        }
        return super.onTouchEvent(event);
    }
}
