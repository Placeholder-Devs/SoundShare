package com.example.soundshare.surround;

import android.content.Context;
import android.graphics.Canvas;
import android.graphics.DashPathEffect;
import android.graphics.Paint;
import android.graphics.RectF;
import android.graphics.Typeface;
import android.text.TextPaint;
import android.text.TextUtils;
import android.util.AttributeSet;
import android.util.TypedValue;
import android.view.HapticFeedbackConstants;
import android.view.MotionEvent;
import android.view.View;

import androidx.annotation.Nullable;
import androidx.core.content.ContextCompat;
import androidx.core.content.res.ResourcesCompat;

import com.example.soundshare.R;

/**
 * Architectural top-down 5.1 listening room map (plan.md Phase 3, uiux_skill.md §6.3).
 *
 * <p>Flat tonal canvas on {@code ss_surface_deep} (20dp radius) with Figtree typography (minimum
 * 12sp), listening-position crosshairs &amp; two concentric rings at 14% {@code ss_text_body}
 * alpha, 28dp safe insets, 48dp minimum hit targets, and four accessible node states:
 * <ol>
 *   <li>Unassigned: dashed 1.5dp {@code ss_hairline} outline on {@code ss_surface}, "Empty" / "Tap to use".</li>
 *   <li>Assigned &amp; Streaming: solid {@code ss_surface} + 2dp {@code ss_accent_teal} ring + 8dp dot.</li>
 *   <li>Assigned &amp; Silent: solid {@code ss_accent_brass} fill + {@code ss_accent_brass_deep_ink} code + "Silent".</li>
 *   <li>Stalled / No signal: {@code ss_stop_surface} fill + 2dp {@code ss_alert_crimson} stroke + dot + "No signal".</li>
 * </ol>
 * Role indices follow wire order FL FR FC LFE SL SR (0..5).
 */
public final class RoomMapView extends View {
    public interface OnPositionTap {
        void onPositionTap(int role);
    }

    private final float[] cx = new float[6], cy = new float[6];
    private float nodeW = 1, nodeH = 1, lx, ly, frontBaseline, barTop, colMaxTextW;

    private final String[] names = new String[6];
    private final boolean[] silentRoles = new boolean[6];
    private final boolean[] stalledRoles = new boolean[6];
    private boolean active;
    private int self = -1;
    private boolean interactive;
    private boolean hostMode;
    private int pressed = -1;
    private OnPositionTap tapListener;

    private final Paint canvasPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint barPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint listenerRingPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint listenerPersonPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint beamPaint = new Paint(Paint.ANTI_ALIAS_FLAG);

    private final Paint nodeSurfacePaint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint nodeBrassPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint nodeStopSurfacePaint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint nodeDashedPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint nodeTealStrokePaint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint nodeSelfBrassStrokePaint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint nodeAlertStrokePaint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint nodePressPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint dotTealPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint dotAlertPaint = new Paint(Paint.ANTI_ALIAS_FLAG);

    private final TextPaint frontPaint = new TextPaint(Paint.ANTI_ALIAS_FLAG);
    private final TextPaint codePaint = new TextPaint(Paint.ANTI_ALIAS_FLAG);
    private final TextPaint subPaint = new TextPaint(Paint.ANTI_ALIAS_FLAG);
    private final TextPaint tagPaint = new TextPaint(Paint.ANTI_ALIAS_FLAG);

    private final RectF rect = new RectF();

    private final int colorTextPrimary;
    private final int colorTextBody;
    private final int colorTextHint;
    private final int colorBrassDeepInk;
    private final int colorStopInk;

    public RoomMapView(Context c) {
        this(c, null);
    }

    public RoomMapView(Context c, @Nullable AttributeSet a) {
        super(c, a);

        colorTextPrimary = color(R.color.ss_text_primary);
        colorTextBody = color(R.color.ss_text_body);
        colorTextHint = color(R.color.ss_text_hint);
        colorBrassDeepInk = color(R.color.ss_accent_brass_deep_ink);
        colorStopInk = color(R.color.ss_stop_ink);

        int colorSurface = color(R.color.ss_surface);
        int colorSurfaceDeep = color(R.color.ss_surface_deep);
        int colorHairline = color(R.color.ss_hairline);
        int colorTeal = color(R.color.ss_accent_teal);
        int colorBrass = color(R.color.ss_accent_brass);
        int colorStopSurface = color(R.color.ss_stop_surface);
        int colorCrimson = color(R.color.ss_alert_crimson);
        int colorRipple = color(R.color.ss_ripple);

        canvasPaint.setColor(colorSurfaceDeep);
        barPaint.setColor(colorHairline);

        // Listening-position crosshairs + 2 concentric rings at 14% alpha of ss_text_body (zero glow).
        listenerRingPaint.setStyle(Paint.Style.STROKE);
        listenerRingPaint.setStrokeWidth(dp(1.2f));
        listenerRingPaint.setColor(withAlpha(colorTextBody, Math.round(0.14f * 255f)));

        listenerPersonPaint.setStyle(Paint.Style.STROKE);
        listenerPersonPaint.setStrokeWidth(dp(1.6f));
        listenerPersonPaint.setStrokeCap(Paint.Cap.ROUND);
        listenerPersonPaint.setColor(colorTextBody);

        beamPaint.setStyle(Paint.Style.STROKE);
        beamPaint.setStrokeWidth(dp(1.1f));
        beamPaint.setColor(withAlpha(colorTextHint, 140));
        beamPaint.setPathEffect(new DashPathEffect(new float[]{dp(3), dp(4)}, 0));

        nodeSurfacePaint.setColor(colorSurface);
        nodeBrassPaint.setColor(colorBrass);
        nodeStopSurfacePaint.setColor(colorStopSurface);

        nodeDashedPaint.setStyle(Paint.Style.STROKE);
        nodeDashedPaint.setStrokeWidth(dp(1.5f));
        nodeDashedPaint.setColor(colorHairline);
        nodeDashedPaint.setPathEffect(new DashPathEffect(new float[]{dp(4), dp(3)}, 0));

        nodeTealStrokePaint.setStyle(Paint.Style.STROKE);
        nodeTealStrokePaint.setStrokeWidth(dp(2f));
        nodeTealStrokePaint.setColor(colorTeal);

        nodeSelfBrassStrokePaint.setStyle(Paint.Style.STROKE);
        nodeSelfBrassStrokePaint.setStrokeWidth(dp(1.5f));
        nodeSelfBrassStrokePaint.setColor(colorBrassDeepInk);

        nodeAlertStrokePaint.setStyle(Paint.Style.STROKE);
        nodeAlertStrokePaint.setStrokeWidth(dp(2f));
        nodeAlertStrokePaint.setColor(colorCrimson);

        nodePressPaint.setColor(colorRipple);

        dotTealPaint.setColor(colorTeal);
        dotAlertPaint.setColor(colorCrimson);

        Typeface semi = ResourcesCompat.getFont(c, R.font.figtree_semibold);
        Typeface med = ResourcesCompat.getFont(c, R.font.figtree_medium);
        Typeface reg = ResourcesCompat.getFont(c, R.font.figtree_regular);

        frontPaint.setTypeface(med != null ? med : Typeface.DEFAULT);
        frontPaint.setTextAlign(Paint.Align.CENTER);
        frontPaint.setTextSize(sp(12));
        frontPaint.setColor(colorTextHint);

        codePaint.setTypeface(semi != null ? semi : Typeface.DEFAULT_BOLD);
        codePaint.setTextAlign(Paint.Align.LEFT);
        codePaint.setTextSize(sp(13));

        subPaint.setTypeface(reg != null ? reg : Typeface.DEFAULT);
        subPaint.setTextAlign(Paint.Align.CENTER);
        subPaint.setTextSize(sp(12));

        tagPaint.setTypeface(med != null ? med : Typeface.DEFAULT);
        tagPaint.setTextAlign(Paint.Align.CENTER);
        tagPaint.setTextSize(sp(12));

        setImportantForAccessibility(IMPORTANT_FOR_ACCESSIBILITY_YES);
        describe();
    }

    // ---------------------------------------------------------------- data

    /** Phone names per role index 0..5 (null or empty: nobody there). */
    public void setNames(@Nullable String[] byRole) {
        for (int i = 0; i < 6; i++) {
            names[i] = byRole != null && i < byRole.length ? byRole[i] : null;
        }
        describe();
        invalidate();
    }

    /** True while audio flows; when false, occupied nodes render in the Silent state. */
    public void setActive(boolean a) {
        if (active != a) {
            active = a;
            describe();
            invalidate();
        }
    }

    /** Marks occupied roles as explicitly silent (e.g. stereo without Virtual 5.1). */
    public void setSilentRoles(@Nullable boolean[] silent) {
        for (int i = 0; i < 6; i++) {
            silentRoles[i] = silent != null && i < silent.length && silent[i];
        }
        describe();
        invalidate();
    }

    /** Marks occupied roles as stalled / no UDP signal. */
    public void setStalledRoles(@Nullable boolean[] stalled) {
        for (int i = 0; i < 6; i++) {
            stalledRoles[i] = stalled != null && i < stalled.length && stalled[i];
        }
        describe();
        invalidate();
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

    /** Speaker mode: whether a tap on any node asks for that position. */
    public void setInteractive(boolean on, @Nullable OnPositionTap l) {
        hostMode = false;
        interactive = on;
        tapListener = l;
        setClickable(on);
        describe();
        invalidate();
    }

    /** Host mode: tapping any occupied speaker node opens speaker management. */
    public void setHostInteractive(boolean on, @Nullable OnPositionTap l) {
        hostMode = true;
        interactive = on;
        tapListener = l;
        setClickable(on);
        describe();
        invalidate();
    }

    private void describe() {
        StringBuilder d = new StringBuilder("Room map.");
        for (int r = 0; r < 6; r++) {
            d.append(' ').append(SurroundUi.roleLabel(r)).append(": ");
            if (!occupied(r)) {
                d.append("empty");
            } else {
                String who = r == self ? "This phone" : names[r];
                d.append(who);
                if (stalledRoles[r]) d.append(", no signal");
                else if (!active || silentRoles[r]) d.append(", silent");
                else d.append(", streaming audio");
            }
            d.append('.');
        }
        if (interactive) {
            d.append(hostMode
                    ? " Tap an occupied speaker to manage it."
                    : " Tap a speaker position to take it.");
        }
        setContentDescription(d.toString());
    }

    private boolean occupied(int r) {
        return r == self || (names[r] != null && !names[r].isEmpty());
    }

    // ---------------------------------------------------------------- layout & measurement

    private int color(int id) {
        return ContextCompat.getColor(getContext(), id);
    }

    private static int withAlpha(int rgb, int alpha) {
        return (rgb & 0x00FFFFFF) | ((alpha & 0xFF) << 24);
    }

    private float dp(float v) {
        return v * getResources().getDisplayMetrics().density;
    }

    private float sp(float v) {
        return TypedValue.applyDimension(TypedValue.COMPLEX_UNIT_SP, v, getResources().getDisplayMetrics());
    }

    private float textHeight(TextPaint p) {
        Paint.FontMetrics fm = p.getFontMetrics();
        return fm.descent - fm.ascent;
    }

    private float safeInset() {
        return dp(28);
    }

    private float computeNodeHeight() {
        return Math.max(dp(38), textHeight(codePaint) + dp(16));
    }

    private float computeLabelBlockHeight() {
        return dp(5) + textHeight(subPaint) + dp(2) + textHeight(tagPaint);
    }

    private float neededHeight(float w) {
        float topSafe = dp(20);
        float bottomSafe = safeInset();
        float frontH = textHeight(frontPaint);
        float nh = computeNodeHeight();
        float lblH = computeLabelBlockHeight();
        float listenerH = dp(54) + dp(4) + frontH;
        float frontRowDrop = nh * 0.55f;
        return topSafe + frontH + dp(6) + dp(4) + dp(14)
                + frontRowDrop + nh + lblH + dp(14)
                + listenerH + dp(14)
                + nh + lblH + dp(12) + nh * 0.4f + bottomSafe;
    }

    @Override
    protected void onMeasure(int wSpec, int hSpec) {
        int w = MeasureSpec.getSize(wSpec);
        int want = (int) Math.ceil(Math.max(w * 0.96f, neededHeight(w)));
        setMeasuredDimension(w, resolveSize(want, hSpec));
    }

    @Override
    protected void onSizeChanged(int w, int h, int oldW, int oldH) {
        super.onSizeChanged(w, h, oldW, oldH);
        if (w <= 0 || h <= 0) return;

        float safe = safeInset();
        nodeH = computeNodeHeight();
        float availCols = Math.max(dp(120), w - safe * 2f);
        nodeW = Math.max(dp(56), Math.min(dp(66), availCols / 3.4f));

        float leftX = Math.max(safe + nodeW * 0.5f, w * 0.20f);
        float centerX = w * 0.5f;
        float rightX = Math.min(w - safe - nodeW * 0.5f, w * 0.80f);
        float edgeSpace = Math.max(dp(40), (leftX - dp(10)) * 2f);
        float colGap = Math.max(dp(40), centerX - leftX);
        colMaxTextW = Math.max(dp(54), Math.min(edgeSpace, colGap - dp(8)));

        float frontH = textHeight(frontPaint);
        float lblH = computeLabelBlockHeight();
        float topSafe = dp(20);

        frontBaseline = topSafe - frontPaint.ascent();
        barTop = topSafe + frontH + dp(5);

        float fcTop = barTop + dp(4) + dp(14);
        float fcCy = fcTop + nodeH * 0.5f;
        float flCy = fcCy + nodeH * 0.55f;
        float frontBottom = flCy + nodeH * 0.5f + lblH;

        float lfeCy = h - safe - lblH - nodeH * 0.5f;
        float lfeTop = lfeCy - nodeH * 0.5f;

        float listenerHalf = dp(27);
        float listenerBelow = dp(27) + dp(4) + frontH;
        ly = (frontBottom + listenerHalf + lfeTop - listenerBelow) * 0.5f;
        lx = centerX;

        float srCy = Math.max(ly + dp(18), Math.min(lfeCy - nodeH * 0.45f, ly + listenerHalf + dp(16)));

        float[] xs = {leftX, rightX, centerX, centerX, leftX, rightX};
        float[] ys = {flCy, flCy, fcCy, lfeCy, srCy, srCy};
        for (int r = 0; r < 6; r++) {
            cx[r] = xs[r];
            cy[r] = ys[r];
        }
    }

    // ---------------------------------------------------------------- drawing

    @Override
    protected void onDraw(Canvas c) {
        float w = getWidth(), h = getHeight();
        if (w <= 0 || h <= 0) return;

        // Flat ss_surface_deep 20dp rounded floorplan canvas (zero border, zero gradient)
        float corner = dp(20);
        rect.set(0, 0, w, h);
        c.drawRoundRect(rect, corner, corner, canvasPaint);

        // Front stage label + subtle bar
        c.drawText("Screen / Front", w * 0.5f, frontBaseline, frontPaint);
        float barW = Math.min(dp(120), w * 0.36f);
        rect.set((w - barW) * 0.5f, barTop, (w + barW) * 0.5f, barTop + dp(4));
        c.drawRoundRect(rect, dp(2), dp(2), barPaint);

        // Subtle signal paths to listener while active
        if (active) {
            for (int r = 0; r < 6; r++) {
                if (occupied(r) && !silentRoles[r] && !stalledRoles[r]) {
                    c.drawLine(cx[r], cy[r], lx, ly, beamPaint);
                }
            }
        }

        drawListener(c, lx, ly);
        for (int r = 0; r < 6; r++) {
            drawSpeaker(c, r, cx[r], cy[r]);
        }
    }

    private void drawListener(Canvas c, float x, float y) {
        float ring1 = dp(18);
        float ring2 = dp(27);
        float crossSpan = ring2 + dp(4);
        c.drawLine(x - crossSpan, y, x + crossSpan, y, listenerRingPaint);
        c.drawLine(x, y - crossSpan, x, y + crossSpan, listenerRingPaint);
        c.drawCircle(x, y, ring1, listenerRingPaint);
        c.drawCircle(x, y, ring2, listenerRingPaint);

        float headR = dp(5);
        c.drawCircle(x, y - dp(5), headR, listenerPersonPaint);
        rect.set(x - dp(9.5f), y + dp(1.5f), x + dp(9.5f), y + dp(14));
        c.drawArc(rect, 180, 180, false, listenerPersonPaint);

        float textY = y + ring2 + dp(4) - frontPaint.ascent();
        frontPaint.setColor(colorTextBody);
        c.drawText((self >= 0 || (interactive && !hostMode)) ? "You" : "Listener", x, textY, frontPaint);
        frontPaint.setColor(colorTextHint);
    }

    private void drawSpeaker(Canvas c, int r, float x, float y) {
        boolean occ = occupied(r);
        boolean mine = r == self;
        boolean stalled = occ && stalledRoles[r];
        boolean silent = occ && !stalled && (!active || silentRoles[r]);
        boolean streaming = occ && !stalled && !silent;

        float halfW = nodeW * 0.5f;
        float halfH = nodeH * 0.5f;
        float radius = dp(12);
        rect.set(x - halfW, y - halfH, x + halfW, y + halfH);

        if (pressed == r) {
            RectF pressRect = new RectF(rect.left - dp(3), rect.top - dp(3),
                    rect.right + dp(3), rect.bottom + dp(3));
            c.drawRoundRect(pressRect, dp(14), dp(14), nodePressPaint);
        }

        // 1. Node shape & border by state
        if (!occ) {
            c.drawRoundRect(rect, radius, radius, nodeSurfacePaint);
            c.drawRoundRect(rect, radius, radius, nodeDashedPaint);
        } else if (stalled) {
            c.drawRoundRect(rect, radius, radius, nodeStopSurfacePaint);
            c.drawRoundRect(rect, radius, radius, nodeAlertStrokePaint);
        } else if (silent) {
            c.drawRoundRect(rect, radius, radius, nodeBrassPaint);
            if (mine) c.drawRoundRect(rect, radius, radius, nodeSelfBrassStrokePaint);
        } else {
            c.drawRoundRect(rect, radius, radius, nodeSurfacePaint);
            c.drawRoundRect(rect, radius, radius, nodeTealStrokePaint);
        }

        // 2. Pill content: optional 8dp indicator dot + role code (FL/FR/FC/LFE/SL/SR)
        String code = SurroundUi.roleCode(r);
        codePaint.setColor(!occ ? colorTextHint
                : stalled ? colorStopInk
                : silent ? colorBrassDeepInk
                : colorTextPrimary);
        float textW = codePaint.measureText(code);
        boolean showDot = streaming || stalled;
        float dotDia = dp(8);
        float dotGap = dp(5);
        float contentW = showDot ? (dotDia + dotGap + textW) : textW;
        float startX = x - contentW * 0.5f;
        float baseline = y - (codePaint.ascent() + codePaint.descent()) * 0.5f;

        if (showDot) {
            c.drawCircle(startX + dotDia * 0.5f, y, dotDia * 0.5f,
                    stalled ? dotAlertPaint : dotTealPaint);
            startX += dotDia + dotGap;
        }
        c.drawText(code, startX, baseline, codePaint);

        // 3. Sub-label ("This phone" / device name / "Tap to use" / "Empty")
        String subLabel;
        if (mine) {
            subLabel = "This phone";
        } else if (occ) {
            subLabel = names[r];
        } else {
            subLabel = (interactive && !hostMode) ? "Tap to use" : "Empty";
        }
        subPaint.setColor(mine ? colorTextPrimary : occ ? colorTextBody : colorTextHint);
        CharSequence fitted = TextUtils.ellipsize(subLabel, subPaint, colMaxTextW, TextUtils.TruncateAt.END);
        float subBaseline = y + halfH + dp(5) - subPaint.ascent();
        c.drawText(fitted, 0, fitted.length(), x, subBaseline, subPaint);

        // 4. Explicit state tag beneath sub-label for Silent or No signal
        if (stalled || silent) {
            String tag = stalled ? "No signal" : "Silent";
            tagPaint.setColor(stalled ? colorStopInk : colorTextBody);
            float tagBaseline = subBaseline + subPaint.descent() + dp(2) - tagPaint.ascent();
            c.drawText(tag, x, tagBaseline, tagPaint);
        }
    }

    // ---------------------------------------------------------------- touch

    private int hit(float tx, float ty) {
        float reachX = Math.max(dp(24), nodeW * 0.65f);
        float reachY = Math.max(dp(24), nodeH * 0.85f);
        int best = -1;
        float bestD = Float.MAX_VALUE;
        for (int r = 0; r < 6; r++) {
            if (hostMode && !occupied(r)) continue;
            float dx = tx - cx[r], dy = ty - cy[r];
            if (Math.abs(dx) <= reachX && Math.abs(dy) <= reachY) {
                float d = dx * dx + dy * dy;
                if (d < bestD) {
                    bestD = d;
                    best = r;
                }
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
                    performHapticFeedback(HapticFeedbackConstants.CONTEXT_CLICK);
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
