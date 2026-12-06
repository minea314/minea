package com.minelab.foldtone;

import android.content.Context;
import android.graphics.Canvas;
import android.graphics.Paint;
import android.graphics.RectF;
import android.graphics.Typeface;
import android.os.SystemClock;
import android.view.View;
import java.util.Locale;

/** Passive readout shared by the real secondary display and the local preview. */
public final class CoverNoteView extends View {
    private static final int BACKGROUND = 0xff0c1020;
    private static final int PANEL = 0xff151d32;
    private static final int WHITE = 0xfff6f3ff;
    private static final int MUTED = 0xffa5afc7;
    private static final int LAVENDER = 0xffc6b4ff;
    private static final int MINT = 0xff79e8d2;
    private static final Typeface REGULAR = Typeface.create("sans-serif", Typeface.NORMAL);
    private static final Typeface MEDIUM = Typeface.create("sans-serif-medium", Typeface.NORMAL);
    private final Paint paint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint.FontMetrics fontMetrics = new Paint.FontMetrics();
    private final RectF shape = new RectF();
    private String note = "—", syllable = "각도 대기", scaleName = "음계 대기";
    private String frequencyText = "— Hz", angleText = "각도 대기";
    private long frequencyTenths = Long.MIN_VALUE, angleTenths = Long.MIN_VALUE;
    private long lastAccessibilityUpdate;
    private double angleFraction;
    private boolean playing, accessibilityPending;
    private final Runnable accessibilityUpdate = () -> {
        accessibilityPending = false;
        refreshAccessibility();
    };

    public CoverNoteView(Context context) {
        super(context);
        setWillNotDraw(false);
        setFocusable(false);
        setClickable(false);
        setImportantForAccessibility(IMPORTANT_FOR_ACCESSIBILITY_YES);
        setContentDescription("폴드톤 음 표시. 각도 입력을 기다리고 있어요.");
    }

    /** The note is selected by the hinge; frequency is the target including tilt bend. */
    public void update(String note, String syllable, double frequencyHz, double hingeAngleDeg,
                       String scaleName, boolean playing) {
        String nextNote = clean(note, "—", 16);
        String nextSyllable = clean(syllable, "각도 대기", 40);
        String nextScale = clean(scaleName, "음계 대기", 100);
        long nextFrequency = finite(frequencyHz) && frequencyHz > 0 && frequencyHz <= 100000
            ? Math.round(frequencyHz * 10) : Long.MIN_VALUE;
        long nextAngle = finite(hingeAngleDeg)
            ? Math.round(Math.max(0, Math.min(180, hingeAngleDeg)) * 10) : Long.MIN_VALUE;
        boolean semanticChange = !this.note.equals(nextNote) || !this.syllable.equals(nextSyllable)
            || !this.scaleName.equals(nextScale) || this.playing != playing;
        if (this.note.equals(nextNote) && this.syllable.equals(nextSyllable)
                && this.scaleName.equals(nextScale) && this.playing == playing
                && frequencyTenths == nextFrequency && angleTenths == nextAngle) return;
        this.note = nextNote;
        this.syllable = nextSyllable;
        this.scaleName = nextScale;
        this.playing = playing;
        if (frequencyTenths != nextFrequency) {
            frequencyTenths = nextFrequency;
            frequencyText = nextFrequency == Long.MIN_VALUE ? "— Hz"
                : String.format(Locale.US, "%.1f Hz", nextFrequency / 10.0);
        }
        if (angleTenths != nextAngle) {
            angleTenths = nextAngle;
            angleFraction = nextAngle == Long.MIN_VALUE ? 0 : nextAngle / 1800.0;
            angleText = nextAngle == Long.MIN_VALUE ? "각도 대기"
                : String.format(Locale.US, "접힘 각도 %.1f°", nextAngle / 10.0);
        }
        long now = SystemClock.elapsedRealtime();
        if (semanticChange || now - lastAccessibilityUpdate >= 500 || lastAccessibilityUpdate == 0) {
            removeCallbacks(accessibilityUpdate);
            accessibilityPending = false;
            refreshAccessibility();
        } else if (!accessibilityPending) {
            accessibilityPending = true;
            postDelayed(accessibilityUpdate, Math.max(1, 500 - (now - lastAccessibilityUpdate)));
        }
        invalidate();
    }

    private void refreshAccessibility() {
        lastAccessibilityUpdate = SystemClock.elapsedRealtime();
        setContentDescription("폴드톤. " + (playing ? "연주 중. " : "준비. ")
            + "선택한 음 " + note + ", " + syllable + ". 목표 주파수 "
            + frequencyText + ". " + scaleName + ". " + angleText);
    }

    @Override protected void onAttachedToWindow() {
        super.onAttachedToWindow();
        refreshAccessibility();
    }

    @Override protected void onDetachedFromWindow() {
        removeCallbacks(accessibilityUpdate);
        accessibilityPending = false;
        super.onDetachedFromWindow();
    }

    @Override protected void onMeasure(int widthMeasureSpec, int heightMeasureSpec) {
        float density = getResources().getDisplayMetrics().density;
        setMeasuredDimension(resolveSize(Math.round(340 * density), widthMeasureSpec),
            resolveSize(Math.round(560 * density), heightMeasureSpec));
    }

    @Override protected void onDraw(Canvas canvas) {
        super.onDraw(canvas);
        canvas.drawColor(BACKGROUND);
        float left = getPaddingLeft(), top = getPaddingTop();
        float width = getWidth() - left - getPaddingRight();
        float height = getHeight() - top - getPaddingBottom();
        if (width <= 0 || height <= 0) return;
        canvas.save();
        canvas.translate(left, top);
        float pad = Math.min(width, height) * .055f;
        if (width > height * 1.18f) drawLandscape(canvas, width, height, pad);
        else drawPortrait(canvas, width, height, pad);
        canvas.restore();
    }

    private void drawPortrait(Canvas canvas, float w, float h, float pad) {
        float cx = w * .5f;
        text(canvas, "FOLDTONE", cx, h * .065f, Math.min(w * .065f, h * .034f),
            w - pad * 2, LAVENDER, MEDIUM);
        status(canvas, cx, h * .135f, Math.min(w * .044f, h * .025f));
        shape.set(pad, h * .205f, w - pad, h * .875f);
        fill(canvas, PANEL, Math.min(w, h) * .075f);
        text(canvas, "각도로 고른 음", cx, h * .254f, Math.min(w * .043f, h * .024f),
            w - pad * 4, MUTED, REGULAR);
        text(canvas, note, cx, h * .387f, Math.min(w * .36f, h * .19f),
            w - pad * 4, WHITE, MEDIUM);
        text(canvas, syllable, cx, h * .520f, Math.min(w * .103f, h * .059f),
            w - pad * 4, MINT, MEDIUM);
        text(canvas, "목표 주파수", cx, h * .622f, Math.min(w * .037f, h * .022f),
            w - pad * 4, MUTED, REGULAR);
        text(canvas, frequencyText, cx, h * .686f, Math.min(w * .097f, h * .054f),
            w - pad * 4, WHITE, MEDIUM);
        paint.setColor(0xff2b3650);
        paint.setStrokeWidth(Math.max(1, w * .003f));
        canvas.drawLine(pad * 2.4f, h * .765f, w - pad * 2.4f, h * .765f, paint);
        text(canvas, scaleName, cx, h * .820f, Math.min(w * .046f, h * .027f),
            w - pad * 4, LAVENDER, REGULAR);
        angle(canvas, w * .19f, w * .81f, h * .929f, Math.min(w * .038f, h * .021f));
    }

    private void drawLandscape(Canvas canvas, float w, float h, float pad) {
        text(canvas, "FOLDTONE", w * .22f, h * .105f, h * .045f,
            w * .34f, LAVENDER, MEDIUM);
        status(canvas, w * .77f, h * .105f, h * .033f);
        shape.set(pad, h * .215f, w - pad, h * .90f);
        fill(canvas, PANEL, Math.min(w, h) * .055f);
        float noteX = w * .29f, detailX = w * .76f;
        text(canvas, "각도로 고른 음", noteX, h * .295f, h * .031f,
            w * .38f, MUTED, REGULAR);
        text(canvas, note, noteX, h * .515f, Math.min(w * .22f, h * .35f),
            w * .39f, WHITE, MEDIUM);
        text(canvas, syllable, noteX, h * .77f, h * .077f,
            w * .39f, MINT, MEDIUM);
        paint.setColor(0xff2b3650);
        paint.setStrokeWidth(Math.max(1, h * .003f));
        canvas.drawLine(w * .535f, h * .30f, w * .535f, h * .81f, paint);
        text(canvas, "목표 주파수", detailX, h * .34f, h * .031f,
            w * .37f, MUTED, REGULAR);
        text(canvas, frequencyText, detailX, h * .47f, h * .093f,
            w * .37f, WHITE, MEDIUM);
        text(canvas, scaleName, detailX, h * .62f, h * .036f,
            w * .36f, LAVENDER, REGULAR);
        angle(canvas, w * .62f, w * .90f, h * .79f, h * .028f);
    }

    private void status(Canvas canvas, float cx, float cy, float size) {
        String label = playing ? "연주 중" : "준비";
        float pillWidth = size * 6.4f, pillHeight = size * 2.1f;
        shape.set(cx - pillWidth * .5f, cy - pillHeight * .5f,
            cx + pillWidth * .5f, cy + pillHeight * .5f);
        fill(canvas, playing ? 0xff15392f : 0xff232c43, pillHeight * .5f);
        paint.setColor(playing ? MINT : MUTED);
        canvas.drawCircle(cx - size * 1.95f, cy, size * .19f, paint);
        text(canvas, label, cx + size * .35f, cy, size, pillWidth * .7f,
            playing ? MINT : MUTED, MEDIUM);
    }

    private void angle(Canvas canvas, float left, float right, float cy, float size) {
        text(canvas, angleText, (left + right) * .5f, cy - size * .85f, size,
            right - left, MUTED, REGULAR);
        float y = cy + size * .60f;
        paint.setStrokeCap(Paint.Cap.ROUND);
        paint.setStrokeWidth(Math.max(2, size * .19f));
        paint.setColor(0xff2b3650);
        canvas.drawLine(left, y, right, y, paint);
        if (angleTenths != Long.MIN_VALUE) {
            paint.setColor(LAVENDER);
            float end = left + (right - left) * (float)angleFraction;
            canvas.drawLine(left, y, end, y, paint);
            canvas.drawCircle(end, y, Math.max(2, size * .22f), paint);
        }
        paint.setStrokeCap(Paint.Cap.BUTT);
    }

    private void fill(Canvas canvas, int color, float radius) {
        paint.setStyle(Paint.Style.FILL);
        paint.setColor(color);
        canvas.drawRoundRect(shape, radius, radius, paint);
    }

    private void text(Canvas canvas, String value, float x, float centerY, float size,
                      float maxWidth, int color, Typeface typeface) {
        paint.setStyle(Paint.Style.FILL);
        paint.setTypeface(typeface);
        paint.setTextSize(Math.max(1, size));
        float measured = paint.measureText(value);
        if (measured > maxWidth && measured > 0) paint.setTextSize(size * maxWidth / measured);
        paint.setTextAlign(Paint.Align.CENTER);
        paint.setColor(color);
        paint.getFontMetrics(fontMetrics);
        canvas.drawText(value, x, centerY - (fontMetrics.ascent + fontMetrics.descent) * .5f, paint);
    }

    private static String clean(String value, String fallback, int maxLength) {
        if (value == null || value.length() == 0) return fallback;
        return value.length() <= maxLength ? value : value.substring(0, maxLength);
    }

    private static boolean finite(double value) {
        return !Double.isNaN(value) && !Double.isInfinite(value);
    }
}
