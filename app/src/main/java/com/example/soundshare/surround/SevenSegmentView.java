package com.example.soundshare.surround;

import android.content.Context;
import android.graphics.Canvas;
import android.graphics.Paint;
import android.graphics.RectF;
import android.graphics.Typeface;
import android.util.AttributeSet;
import android.view.View;

import androidx.core.content.ContextCompat;
import androidx.core.content.res.ResourcesCompat;

import com.example.soundshare.R;

/**
 * The host's pairing code, shown the way people will type it: one tile per digit, grouped
 * 3 + 3 (a space in the text is the group gap). Plain Figtree digits with tabular figures; no
 * display effects. TalkBack reads the digits one by one. (The class keeps its old name so the
 * layout and tests are unchanged.)
 */
public final class SevenSegmentView extends View {
    private static final float TILE_ASPECT = 0.78f;  // tile width / height
    private static final float TILE_GAP = 0.14f;     // between tiles, in tile widths
    private static final float GROUP_GAP = 0.55f;    // the space between groups, in tile widths

    private final Paint tile = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint digit = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final RectF r = new RectF();
    private String text = "";

    public SevenSegmentView(Context c) {
        this(c, null);
    }

    public SevenSegmentView(Context c, AttributeSet a) {
        super(c, a);
        tile.setColor(ContextCompat.getColor(c, R.color.ss_surface_2));
        digit.setColor(ContextCompat.getColor(c, R.color.ss_text));
        digit.setTextAlign(Paint.Align.CENTER);
        Typeface tf = ResourcesCompat.getFont(c, R.font.figtree_semibold);
        if (tf != null) digit.setTypeface(tf);
        digit.setFontFeatureSettings("tnum");
        setImportantForAccessibility(IMPORTANT_FOR_ACCESSIBILITY_YES);
    }

    public void setText(String t) {
        String n = t == null ? "" : t;
        if (n.equals(text)) return;
        text = n;
        StringBuilder spoken = new StringBuilder("Pairing code");
        for (char ch : n.toCharArray()) if (ch != ' ') spoken.append(' ').append(ch);
        setContentDescription(spoken.toString());
        requestLayout();
        invalidate();
    }

    public String getText() {
        return text;
    }

    private float dp(float v) {
        return v * getResources().getDisplayMetrics().density;
    }

    private float widthFor(float h) {
        float w = h * TILE_ASPECT, total = 0;
        for (int i = 0; i < text.length(); i++) {
            total += text.charAt(i) == ' ' ? w * GROUP_GAP : w;
            if (i < text.length() - 1) total += w * TILE_GAP;
        }
        return total;
    }

    @Override
    protected void onMeasure(int wSpec, int hSpec) {
        int h = resolveSize((int) dp(64) + getPaddingTop() + getPaddingBottom(), hSpec);
        float tileH = h - getPaddingTop() - getPaddingBottom();
        int want = (int) Math.ceil(widthFor(tileH)) + getPaddingLeft() + getPaddingRight();
        int w = resolveSize(want, wSpec);
        // Too narrow: shrink the tiles to fit instead of clipping them.
        if (w < want && want > 0) {
            float scale = (float) (w - getPaddingLeft() - getPaddingRight())
                    / (want - getPaddingLeft() - getPaddingRight());
            h = (int) (getPaddingTop() + getPaddingBottom() + tileH * scale);
        }
        setMeasuredDimension(w, h);
    }

    @Override
    protected void onDraw(Canvas c) {
        float h = getHeight() - getPaddingTop() - getPaddingBottom();
        if (h <= 0 || text.isEmpty()) return;
        float w = h * TILE_ASPECT;
        float x = getPaddingLeft()
                + (getWidth() - getPaddingLeft() - getPaddingRight() - widthFor(h)) / 2f;
        float y = getPaddingTop();
        float radius = h * 0.18f;
        digit.setTextSize(h * 0.56f);
        float baseline = y + h / 2f - (digit.descent() + digit.ascent()) / 2f;
        for (int i = 0; i < text.length(); i++) {
            char ch = text.charAt(i);
            if (ch == ' ') {
                x += w * GROUP_GAP + w * TILE_GAP;
                continue;
            }
            r.set(x, y, x + w, y + h);
            c.drawRoundRect(r, radius, radius, tile);
            c.drawText(String.valueOf(ch), x + w / 2f, baseline, digit);
            x += w + w * TILE_GAP;
        }
    }
}
