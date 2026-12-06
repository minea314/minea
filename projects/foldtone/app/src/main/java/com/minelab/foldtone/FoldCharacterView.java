package com.minelab.foldtone;

import android.content.Context;
import android.graphics.Bitmap;
import android.graphics.BitmapFactory;
import android.graphics.Canvas;
import android.graphics.Color;
import android.graphics.LinearGradient;
import android.graphics.Matrix;
import android.graphics.Paint;
import android.graphics.Path;
import android.graphics.RadialGradient;
import android.graphics.RectF;
import android.graphics.Shader;
import android.os.SystemClock;
import android.view.View;

/**
 * A character-only instrument view. The transparent PNG is never modified;
 * its mouth is animated with vector shapes drawn over the original asset.
 */
public final class FoldCharacterView extends View {
    // Face geometry is normalized to the complete PNG, not the View.
    private static final float MOUTH_CENTER_X = (float)CharacterMotion.MOUTH_CENTER_X;
    private static final float MOUTH_CENTER_Y = (float)CharacterMotion.MOUTH_CENTER_Y;
    private static final int STAGE_BACKGROUND = Color.rgb(12, 16, 32);
    private static final Object BITMAP_LOCK = new Object();
    private static Bitmap sharedBitmap;

    private final CharacterMotion motion = new CharacterMotion();
    private final Bitmap character;
    private final Paint bitmapPaint = new Paint(Paint.ANTI_ALIAS_FLAG | Paint.FILTER_BITMAP_FLAG);
    private final Paint paint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint cavityPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint tonguePaint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint glowPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint shadowPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Path mouthClip = new Path();
    private final RectF unit = new RectF(0, 0, 1, 1);
    private final RectF mouth = new RectF();
    private final RectF rim = new RectF();
    private final RectF tongue = new RectF();
    private final RectF shape = new RectF();
    private final Matrix cavityMatrix = new Matrix();
    private final Matrix tongueMatrix = new Matrix();
    private final LinearGradient cavityGradient = new LinearGradient(0, 0, 0, 1,
        new int[] {0xff211427, 0xff34172f, 0xff642b4e}, null, Shader.TileMode.CLAMP);
    private final LinearGradient tongueGradient = new LinearGradient(0, 0, 0, 1,
        new int[] {0xfff5a2b8, 0xffc9628b}, null, Shader.TileMode.CLAMP);
    private float drawWidth, drawHeight, centerX, centerY;
    private boolean stageMode, sounding, attached;
    private long lastFrameNs;

    public FoldCharacterView(Context context) {
        super(context);
        character = loadCharacter(context);
        setContentDescription("접힘 각도에 따라 입을 벌리는 폴드톤 캐릭터");
        setImportantForAccessibility(View.IMPORTANT_FOR_ACCESSIBILITY_YES);
        setWillNotDraw(false);
        cavityPaint.setShader(cavityGradient);
        tonguePaint.setShader(tongueGradient);
    }

    public void update(double physicalAngleDeg, double tiltDeg, boolean sounding) {
        motion.setTargets(physicalAngleDeg, tiltDeg);
        this.sounding = sounding;
        invalidate();
    }

    public void setStageMode(boolean enabled) {
        if (stageMode == enabled) return;
        stageMode = enabled;
        calculateLayout(getWidth(), getHeight());
        invalidate();
    }

    @Override protected void onAttachedToWindow() {
        super.onAttachedToWindow();
        attached = true;
        lastFrameNs = 0;
        invalidate();
    }

    @Override protected void onDetachedFromWindow() {
        attached = false;
        lastFrameNs = 0;
        super.onDetachedFromWindow();
    }

    @Override protected void onWindowVisibilityChanged(int visibility) {
        super.onWindowVisibilityChanged(visibility);
        lastFrameNs = 0;
        if (visibility == VISIBLE) invalidate();
    }

    @Override protected void onSizeChanged(int w, int h, int oldw, int oldh) {
        super.onSizeChanged(w, h, oldw, oldh);
        calculateLayout(w, h);
    }

    private void calculateLayout(int width, int height) {
        float aspect = character == null ? 1f : (float)character.getWidth() / character.getHeight();
        float availableWidth = Math.max(0, width - getPaddingLeft() - getPaddingRight());
        float availableHeight = Math.max(0, height - getPaddingTop() - getPaddingBottom());
        // Enough room for the complete character, its subtle roll and breathing.
        float maxW = availableWidth * (stageMode ? .84f : .90f);
        float maxH = availableHeight * (stageMode ? .84f : .92f);
        drawWidth = Math.min(maxW, maxH * aspect);
        drawHeight = drawWidth / aspect;
        centerX = getPaddingLeft() + availableWidth * .5f;
        centerY = getPaddingTop() + availableHeight * .5f;
        float radius = Math.max(1, Math.min(availableWidth, availableHeight) * .51f);
        glowPaint.setShader(new RadialGradient(centerX, centerY, radius,
            new int[] {0x303f487d, 0x12273553, 0x00273553}, null, Shader.TileMode.CLAMP));
        shadowPaint.setColor(0x30000000);
    }

    @Override protected void onDraw(Canvas canvas) {
        super.onDraw(canvas);
        if (stageMode) canvas.drawColor(STAGE_BACKGROUND);
        if (drawWidth <= 0 || drawHeight <= 0) return;
        long now = SystemClock.elapsedRealtimeNanos();
        double dt = lastFrameNs == 0 ? 1.0 / 60.0 : (now - lastFrameNs) / 1_000_000_000.0;
        lastFrameNs = now;
        motion.advance(dt);
        if (stageMode) canvas.drawRect(0, 0, getWidth(), getHeight(), glowPaint);
        double seconds = now / 1_000_000_000.0;
        float bob = (float)(Math.sin(seconds * 1.65) * drawHeight * (sounding ? .0034 : .0018));
        shape.set(centerX - drawWidth * .19f, centerY + drawHeight * .426f,
            centerX + drawWidth * .19f, centerY + drawHeight * .454f);
        canvas.drawOval(shape, shadowPaint);

        canvas.save();
        canvas.translate(centerX, centerY + bob);
        canvas.rotate((float)motion.getTiltDegrees());
        canvas.translate(-drawWidth * .5f, -drawHeight * .5f);
        canvas.scale(drawWidth, drawHeight);
        if (character != null) {
            canvas.save();
            // Only the outermost blank-canvas specks are clipped; the full character stays visible.
            canvas.clipRect(.008f, .008f, .992f, .992f);
            canvas.drawBitmap(character, null, unit, bitmapPaint);
            canvas.restore();
        } else drawFallback(canvas);
        drawMouth(canvas, (float)motion.getOpenFraction());
        canvas.restore();

        if (attached && getWindowVisibility() == VISIBLE && isShown()) {
            postInvalidateDelayed(stageMode ? 16 : 33);
        }
    }

    private void drawMouth(Canvas canvas, float openness) {
        // This source PNG has a blank lower face; even the closed mouth is drawn here.
        float width = (float)CharacterMotion.mouthWidth(openness);
        float height = (float)CharacterMotion.mouthHeight(openness);
        float cy = MOUTH_CENTER_Y;
        mouth.set(MOUTH_CENTER_X - width * .5f, cy - height * .5f,
            MOUTH_CENTER_X + width * .5f, cy + height * .5f);
        rim.set(mouth);
        rim.inset(-.003f, -.003f);
        paint.setShader(null);
        paint.setStyle(Paint.Style.FILL);
        paint.setColor(0xff7d4c61);
        paint.setAlpha(190);
        canvas.drawOval(rim, paint);
        cavityMatrix.setScale(width, height);
        cavityMatrix.postTranslate(mouth.left, mouth.top);
        cavityGradient.setLocalMatrix(cavityMatrix);
        cavityPaint.setAlpha(255);
        canvas.drawOval(mouth, cavityPaint);

        if (openness > .10f) {
            mouthClip.reset();
            mouthClip.addOval(mouth, Path.Direction.CW);
            canvas.save();
            canvas.clipPath(mouthClip);
            tongue.set(mouth.left + width * .17f, mouth.top + height * .69f,
                mouth.right - width * .12f, mouth.bottom + height * .34f);
            tongueMatrix.setScale(tongue.width(), tongue.height());
            tongueMatrix.postTranslate(tongue.left, tongue.top);
            tongueGradient.setLocalMatrix(tongueMatrix);
            tonguePaint.setAlpha(Math.round(255 * Math.min(1f, (openness - .10f) / .18f)));
            canvas.drawOval(tongue, tonguePaint);
            canvas.restore();
        }
        paint.setAlpha(255);
    }

    /** A native illustration remains available if a resource cannot be decoded. */
    private void drawFallback(Canvas canvas) {
        paint.setShader(null);
        paint.setStyle(Paint.Style.FILL);
        paint.setAlpha(255);
        paint.setColor(0xffb2a1ff);
        shape.set(.36f, .63f, .64f, .86f);
        canvas.drawRoundRect(shape, .10f, .10f, paint);
        paint.setColor(0xff69e0cf);
        shape.set(.29f, .80f, .46f, .89f); canvas.drawOval(shape, paint);
        shape.set(.54f, .80f, .71f, .89f); canvas.drawOval(shape, paint);
        paint.setColor(0xfffff0da);
        shape.set(.16f, .12f, .84f, .72f); canvas.drawOval(shape, paint);
        paint.setColor(0xff322738);
        shape.set(.335f, .315f, .385f, .387f); canvas.drawOval(shape, paint);
        shape.set(.615f, .315f, .665f, .387f); canvas.drawOval(shape, paint);
        if (motion.getOpenFraction() < .001) {
            paint.setStrokeWidth(.008f);
            paint.setStrokeCap(Paint.Cap.ROUND);
            canvas.drawLine(.445f, MOUTH_CENTER_Y, .555f, MOUTH_CENTER_Y, paint);
        }
    }

    private static Bitmap loadCharacter(Context context) {
        synchronized (BITMAP_LOCK) {
            if (sharedBitmap != null && !sharedBitmap.isRecycled()) return sharedBitmap;
            int id = context.getResources().getIdentifier("foldtone_character", "drawable", context.getPackageName());
            if (id == 0) return null;
            try {
                BitmapFactory.Options options = new BitmapFactory.Options();
                options.inScaled = false;
                options.inPreferredConfig = Bitmap.Config.ARGB_8888;
                sharedBitmap = BitmapFactory.decodeResource(context.getResources(), id, options);
                return sharedBitmap;
            } catch (RuntimeException ignored) { return null; }
            catch (OutOfMemoryError ignored) { return null; }
        }
    }
}
