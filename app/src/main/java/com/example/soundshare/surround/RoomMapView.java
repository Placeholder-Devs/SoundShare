package com.example.soundshare.surround;

import android.content.Context;
import android.graphics.Canvas;
import android.graphics.Paint;
import android.graphics.DashPathEffect;
import android.graphics.RectF;
import android.graphics.Typeface;
import android.text.TextPaint;
import android.text.TextUtils;
import android.util.AttributeSet;
import android.util.TypedValue;
import android.view.MotionEvent;
import android.view.View;

import androidx.core.content.ContextCompat;

import com.example.soundshare.R;

/**
 * Top-down map of the listening room: a speaker per position, filled in the accent colour when a
 * phone holds it and drawn as a faint outline when empty, a small lamp per speaker (on while
 * audio flows), dotted lines to the listener, and plain Figtree labels. Flat drawing, no glow.
 * The view sits on an inset panel (its background); everything is drawn inside a 10 dp inset.
 *
 * <p>Host: shows which phone holds which position. Speaker: highlights this phone's position
 * and, when interactive, a tap on a cone asks for that position. Role indices follow the wire
 * order FL FR FC LFE SL SR (SPEC §12.1).
 */
public final class RoomMapView extends View {
    public interface OnPositionTap {
        void onPositionTap(int role);
    }

    /** Cone x positions (fractions of width) for roles 0..5: FL FR FC LFE SL SR. */
    private static final float[] POS_X = {0.16f, 0.84f, 0.50f, 0.50f, 0.13f, 0.87f};
    private static final float HEIGHT_RATIO = 0.92f;
    private static final float CONE = 0.075f;     // cone radius, fraction of min(w, h)
    private static final float HEAD = 0.03f;      // listener head radius, fraction of min(w, h)
    private static final float HALO = 1.45f;      // largest ring drawn around a cone, in radii

    // Geometry computed from the real size in onSizeChanged (nothing is placed by guesswork, so
    // labels never sit under a cone and nothing is clipped at the edges).
    private final float[] cx = new float[6], cy = new float[6];
    private float rad = 1, lx, ly, frontBaseline, barTop;

    private final String[] names = new String[6];
    private boolean active;
    private int self = -1;
    private boolean interactive;
    private int pressed = -1;
    private OnPositionTap tapListener;

    private final Paint room = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint screen = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint ring = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint ringLit = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint capLit = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint capOff = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint lampOn = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint lampOff = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint beam = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint person = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint press = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final TextPaint label = new TextPaint(Paint.ANTI_ALIAS_FLAG);
    private final TextPaint sub = new TextPaint(Paint.ANTI_ALIAS_FLAG);
    private final RectF rect = new RectF();
    private final int vfd, vfdDim, vfdSoft, faint;

    public RoomMapView(Context c) {
        this(c, null);
    }

    public RoomMapView(Context c, AttributeSet a) {
        super(c, a);
        vfd = color(R.color.ss51_vfd);
        vfdDim = color(R.color.ss51_vfd_dim);
        vfdSoft = color(R.color.ss51_vfd_soft);
        faint = color(R.color.ss51_legend_faint);
        // Empty positions: the divider tone.
        int unlit = color(R.color.ss_divider);

        room.setStyle(Paint.Style.STROKE);
        room.setStrokeWidth(dp(1));
        room.setColor(unlit);
        screen.setColor(vfdDim);
        ring.setStyle(Paint.Style.STROKE);
        ring.setStrokeWidth(dp(2));
        ring.setColor(unlit);
        ringLit.setStyle(Paint.Style.STROKE);
        ringLit.setStrokeWidth(dp(2));
        ringLit.setColor(vfd);
        capLit.setColor(vfd);
        capOff.setColor(unlit);
        lampOn.setColor(vfd);
        lampOff.setColor(unlit);
        beam.setStyle(Paint.Style.STROKE);
        beam.setStrokeWidth(dp(1));
        beam.setColor(color(R.color.ss_text_3));
        beam.setPathEffect(new DashPathEffect(new float[]{dp(3), dp(4)}, 0));
        person.setStyle(Paint.Style.STROKE);
        person.setStrokeWidth(dp(1.5f));
        person.setColor(vfdDim);
        press.setColor(color(R.color.ss51_vfd_ghost));
        Typeface semi = androidx.core.content.res.ResourcesCompat.getFont(c, R.font.figtree_semibold);
        Typeface reg = androidx.core.content.res.ResourcesCompat.getFont(c, R.font.figtree_regular);
        label.setTypeface(semi != null ? semi : Typeface.DEFAULT_BOLD);
        label.setTextAlign(Paint.Align.CENTER);
        label.setTextSize(sp(11));
        sub.setTypeface(reg != null ? reg : Typeface.DEFAULT);
        sub.setTextAlign(Paint.Align.CENTER);
        sub.setTextSize(sp(11));
        setImportantForAccessibility(IMPORTANT_FOR_ACCESSIBILITY_YES);
        describe();
    }

    // ---------------------------------------------------------------- data

    /** Phone names per role index 0..5 (null or empty: nobody there). */
    public void setNames(String[] byRole) {
        for (int i = 0; i < 6; i++) names[i] = byRole != null && i < byRole.length ? byRole[i] : null;
        describe();
        invalidate();
    }

    /** True while audio flows: occupied positions light their lamps and beams. */
    public void setActive(boolean a) {
        if (active != a) {
            active = a;
            invalidate();
        }
    }

    /** This phone's own position (speaker mode), or -1. */
    public void setSelf(int role) {
        int r = role >= 0 && role < 6 ? role : -1;
        if (self != r) {
            self = r;
            describe();
            invalidate();
        }
    }

    /** Whether a tap on a cone asks for that position. */
    public void setInteractive(boolean on, OnPositionTap l) {
        interactive = on;
        tapListener = l;
        setClickable(on);
        describe();
    }

    private void describe() {
        StringBuilder d = new StringBuilder("Room map.");
        for (int r = 0; r < 6; r++) {
            d.append(' ').append(SurroundUi.roleLabel(r)).append(": ");
            if (r == self) d.append("this phone");
            else if (occupied(r)) d.append(names[r]);
            else d.append("empty");
            d.append('.');
        }
        if (interactive) d.append(" Tap a speaker to take that position.");
        setContentDescription(d.toString());
    }

    private boolean occupied(int r) {
        return r == self || (names[r] != null && !names[r].isEmpty());
    }

    // ---------------------------------------------------------------- layout and drawing

    private int color(int id) {
        return ContextCompat.getColor(getContext(), id);
    }

    private float dp(float v) {
        return v * getResources().getDisplayMetrics().density;
    }

    private float sp(float v) {
        return TypedValue.applyDimension(TypedValue.COMPLEX_UNIT_SP, v, getResources().getDisplayMetrics());
    }

    /** Room inset, gaps and the height of a cone's two label lines below its rim. */
    private float inset() { return dp(10); }
    private float gap() { return dp(8); }
    private float labelBlock() { return dp(34); }

    /**
     * Height that fits every element for width {@code w}: FRONT label and bar, the front row and
     * its labels, the listener and its label, the sub and its labels, plus gaps.
     */
    private float neededHeight(float w) {
        float r = w * CONE, head = w * HEAD;
        float fixed = inset() + dp(16) + dp(6) + dp(4) + gap()      // label, bar, gap
                + labelBlock() + gap()                               // front-row labels
                + dp(15) + gap()                                     // listener label
                + labelBlock() + dp(4) + inset();                    // sub labels, bottom
        return fixed + r * (HALO + 1 + HALO + 1) + head * 5.4f;
    }

    @Override
    protected void onSizeChanged(int w, int h, int oldW, int oldH) {
        super.onSizeChanged(w, h, oldW, oldH);
        float m = Math.min(w, h);
        rad = Math.max(1f, m * CONE);
        float head = m * HEAD;
        frontBaseline = inset() + dp(16);                 // "FRONT", above the screen bar
        barTop = frontBaseline + dp(6);                   // 4 dp tall bar
        float clear = rad * HALO;
        float topY = barTop + dp(4) + gap() + clear;      // centre cone: below the bar and label
        float subY = h - inset() - dp(4) - labelBlock() - rad; // sub labels end inside the room
        float topLabelsEnd = topY + rad * 0.6f + rad + labelBlock(); // FL/FR sit a little lower
        float subTop = subY - clear;
        // Listener block: head*2.2 above its centre, head*3.2 + 15 dp (label) below; centre it.
        ly = (topLabelsEnd + head * 2.2f + subTop - head * 3.2f - dp(15)) / 2f;
        lx = w * 0.5f;
        float[] y = {topY + rad * 0.6f, topY + rad * 0.6f, topY, subY, ly + rad * 1.2f, ly + rad * 1.2f};
        for (int r = 0; r < 6; r++) {
            cx[r] = w * POS_X[r];
            cy[r] = y[r];
        }
    }

    @Override
    protected void onMeasure(int wSpec, int hSpec) {
        int w = MeasureSpec.getSize(wSpec);
        int want = (int) Math.ceil(Math.max(w * HEIGHT_RATIO, neededHeight(w)));
        setMeasuredDimension(w, resolveSize(want, hSpec));
    }


    @Override
    protected void onDraw(Canvas c) {
        float w = getWidth(), h = getHeight();
        if (w <= 0 || h <= 0) return;
        float inset = inset();
        rect.set(inset, inset, w - inset, h - inset);
        c.drawRoundRect(rect, dp(10), dp(10), room);

        // Front of the room: the engraved label, then the lit screen bar under it.
        label.setColor(vfdDim);
        c.drawText("Front", w * 0.5f, frontBaseline, label);
        rect.set(w * 0.34f, barTop, w * 0.66f, barTop + dp(4));
        c.drawRoundRect(rect, dp(2), dp(2), screen);

        if (active) {
            for (int r = 0; r < 6; r++) {
                if (occupied(r)) c.drawLine(cx[r], cy[r], lx, ly, beam);
            }
        }
        drawListener(c, lx, ly);
        for (int r = 0; r < 6; r++) drawSpeaker(c, r, cx[r], cy[r], rad);
    }

    private void drawListener(Canvas c, float x, float y) {
        float head = Math.min(getWidth(), getHeight()) * 0.03f;
        c.drawCircle(x, y - head * 1.2f, head, person);
        rect.set(x - head * 2.1f, y + head * 0.2f, x + head * 2.1f, y + head * 3.6f);
        c.drawArc(rect, 180, 180, false, person);
        label.setColor(vfdDim);
        c.drawText(self >= 0 || interactive ? "You" : "Listener", x, y + head * 3.2f + dp(12), label);
    }

    private void drawSpeaker(Canvas c, int r, float x, float y, float rad) {
        boolean occ = occupied(r);
        boolean mine = r == self;
        if (pressed == r) c.drawCircle(x, y, rad * 1.45f, press);
        // Speaker icon: surround ring, cone edge and dust cap, lit or unlit as a whole.
        Paint stroke = occ ? ringLit : ring;
        c.drawCircle(x, y, rad, stroke);
        c.drawCircle(x, y, rad * 0.62f, stroke);
        c.drawCircle(x, y, rad * 0.26f, occ ? capLit : capOff);
        if (mine) c.drawCircle(x, y, rad * 1.28f, ringLit);
        // Channel lamp, top right of the cone.
        c.drawCircle(x + rad * 0.95f, y - rad * 0.95f, dp(3.2f), occ && active ? lampOn : lampOff);

        label.setColor(occ ? vfd : vfdDim);
        float ty = y + rad + dp(15);
        c.drawText(SurroundUi.roleShort(r), x, ty, label);
        String who = mine ? "THIS PHONE" : occ ? names[r] : (interactive ? "tap to use" : "empty");
        sub.setColor(mine ? vfd : occ ? vfdSoft : faint);
        CharSequence fit = TextUtils.ellipsize(who, sub, getWidth() * 0.27f, TextUtils.TruncateAt.END);
        c.drawText(fit, 0, fit.length(), x, ty + dp(14), sub);
    }

    // ---------------------------------------------------------------- touch

    private int hit(float tx, float ty) {
        float reach = rad * 1.9f;
        int best = -1;
        float bestD = reach * reach;
        for (int r = 0; r < 6; r++) {
            float dx = tx - cx[r], dy = ty - cy[r];
            float d = dx * dx + dy * dy;
            if (d <= bestD) {
                bestD = d;
                best = r;
            }
        }
        return best;
    }

    @Override
    public boolean onTouchEvent(MotionEvent e) {
        if (!interactive || !isEnabled()) return super.onTouchEvent(e);
        switch (e.getActionMasked()) {
            case MotionEvent.ACTION_DOWN:
                pressed = hit(e.getX(), e.getY());
                invalidate();
                return pressed >= 0;
            case MotionEvent.ACTION_UP: {
                int r = hit(e.getX(), e.getY());
                boolean tap = r >= 0 && r == pressed;
                pressed = -1;
                invalidate();
                if (tap) {
                    performClick();
                    if (tapListener != null) tapListener.onPositionTap(r);
                }
                return true;
            }
            case MotionEvent.ACTION_CANCEL:
                pressed = -1;
                invalidate();
                return true;
            default:
                return true;
        }
    }

    @Override
    public boolean performClick() {
        return super.performClick();
    }
}
