package com.minelab.foldtone;

import android.content.Context;
import android.graphics.Canvas;
import android.graphics.Color;
import android.graphics.Paint;
import android.graphics.Path;
import android.graphics.RectF;
import android.view.View;

/** Small original fold-shaped instrument, drawn natively at any display density. */
public final class InstrumentView extends View {
    private final Paint p = new Paint(3);
    private final Path path = new Path();
    private final ControlModel model;
    private double angle = 105;
    private boolean sounding;
    private float phase;

    public InstrumentView(Context context, ControlModel model) {
        super(context);
        this.model = model;
        setImportantForAccessibility(IMPORTANT_FOR_ACCESSIBILITY_NO);
    }
    public void update(double degrees, boolean gate) {
        angle = ControlModel.finite(degrees) ? degrees : 105;
        sounding = gate;
        phase += gate ? 0.20f : 0.035f;
        invalidate();
    }
    @Override protected void onDraw(Canvas c) {
        super.onDraw(c);
        float w = getWidth(), h = getHeight(), d = getResources().getDisplayMetrics().density;
        float cx = w / 2, cy = h * 0.39f;
        float unit = Math.min(h * 0.36f, w * 0.16f);
        float wing = unit * (0.62f + (float)(ControlModel.clamp(angle, 0, 180) / 180) * 0.48f);
        float top = cy - unit * 0.68f, bot = cy + unit * 0.68f;
        p.setStyle(Paint.Style.FILL);
        p.setColor(Color.rgb(36, 37, 65));
        c.drawCircle(cx, cy, unit * 1.36f, p);
        p.setStyle(Paint.Style.STROKE);
        p.setStrokeWidth(d);
        p.setColor(Color.rgb(65, 63, 98));
        c.drawCircle(cx, cy, unit * 1.52f, p);
        p.setStyle(Paint.Style.FILL);
        path.reset();
        path.moveTo(cx - 4 * d, top + unit * .26f);
        path.lineTo(cx - wing, top);
        path.lineTo(cx - wing, bot - unit * .24f);
        path.lineTo(cx - 4 * d, bot);
        path.close();
        p.setColor(Color.rgb(171, 150, 255));
        c.drawPath(path, p);
        path.reset();
        path.moveTo(cx + 4 * d, top + unit * .26f);
        path.lineTo(cx + wing, top);
        path.lineTo(cx + wing, bot - unit * .24f);
        path.lineTo(cx + 4 * d, bot);
        path.close();
        p.setColor(Color.rgb(105, 224, 207));
        c.drawPath(path, p);
        p.setColor(Color.rgb(20, 25, 40));
        float eyes = Math.max(12 * d, wing * .5f);
        c.drawRoundRect(new RectF(cx - eyes - 2 * d, cy - 7 * d, cx - eyes + 3 * d, cy + 2 * d), 3 * d, 3 * d, p);
        c.drawRoundRect(new RectF(cx + eyes - 3 * d, cy - 7 * d, cx + eyes + 2 * d, cy + 2 * d), 3 * d, 3 * d, p);
        float mouth = sounding ? 8 * d + (float)Math.sin(phase) * 2 * d : 2.0f * d;
        p.setColor(Color.rgb(255, 189, 147));
        c.drawOval(new RectF(cx - 12 * d, cy + 9 * d, cx + 12 * d, cy + 9 * d + mouth), p);

        float waveY = h * .80f;
        p.setStyle(Paint.Style.STROKE);
        p.setStrokeWidth(2 * d);
        p.setStrokeCap(Paint.Cap.ROUND);
        p.setColor(sounding ? Color.rgb(171, 150, 255) : Color.rgb(70, 76, 105));
        path.reset();
        for (int i = 0; i <= 96; i++) {
            float x = w * .13f + w * .74f * i / 96;
            float envelope = (float)Math.sin(Math.PI * i / 96);
            float amp = sounding ? 11 * d : 2 * d;
            float y = waveY + envelope * amp * (float)Math.sin(i * (.32 + model.fraction() * .16) - phase);
            if (i == 0) path.moveTo(x, y); else path.lineTo(x, y);
        }
        c.drawPath(path, p);
        p.setStyle(Paint.Style.FILL);
        int count = model.noteCount();
        float railY = h - 4 * d, left = w * .10f, span = w * .80f;
        for (int i = 0; i < count; i++) {
            boolean on = model.scale == 4 ? Math.abs(i / (double)(count - 1) - model.fraction()) < .03 : i == model.noteIndex();
            p.setColor(on ? Color.rgb(105, 224, 207) : Color.rgb(53, 61, 84));
            c.drawCircle(left + span * i / (count - 1), railY, (on ? 3 : 2) * d, p);
        }
    }
}
