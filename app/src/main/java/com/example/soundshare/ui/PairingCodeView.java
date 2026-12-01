package com.example.soundshare.ui;

import android.content.ClipData;
import android.content.ClipboardManager;
import android.content.Context;
import android.content.res.TypedArray;
import android.graphics.Canvas;
import android.graphics.Paint;
import android.graphics.RectF;
import android.graphics.Typeface;
import android.text.Editable;
import android.text.InputFilter;
import android.text.InputType;
import android.text.TextWatcher;
import android.util.AttributeSet;
import android.view.Gravity;
import android.view.HapticFeedbackConstants;
import android.view.View;
import android.view.ViewGroup;
import android.view.inputmethod.EditorInfo;
import android.view.inputmethod.InputMethodManager;
import android.widget.Button;
import android.widget.EditText;
import android.widget.LinearLayout;
import android.widget.Toast;

import androidx.annotation.Nullable;
import androidx.core.content.ContextCompat;
import androidx.core.content.res.ResourcesCompat;

import com.example.soundshare.R;

/**
 * Reusable 6-digit 3 + 3 pairing code component (plan.md Phase 1, uiux_skill.md §6.1).
 *
 * <p>Supports:
 * <ul>
 *   <li><b>Host display mode</b>: 3 + 3 Champagne Brass tiles ({@code ss_pairing_tile_bg} /
 *       {@code ss_pairing_tile_ink}) with optional "Copy IP &amp; code" / "Copy code" button.</li>
 *   <li><b>Speaker / Join input mode</b>: numeric keyboard + 6-digit paste support + 2dp
 *       Acoustic Teal ({@code ss_accent_teal}) active tile focus stroke.</li>
 * </ul>
 * Responsive on 360dp screens (296dp inner width budget) with a grouped TalkBack announcement.
 */
public class PairingCodeView extends LinearLayout {

    public interface OnCodeCompleteListener {
        void onCodeComplete(String code6);
    }

    private final TileRow tileRow;
    private final EditText hiddenInput;
    private final Button copyButton;
    private boolean inputMode;
    private boolean showCopy;
    private String code = "";
    private String hostIp = "";
    private OnCodeCompleteListener completeListener;

    public PairingCodeView(Context context) {
        this(context, null);
    }

    public PairingCodeView(Context context, @Nullable AttributeSet attrs) {
        super(context, attrs);
        setOrientation(VERTICAL);
        setGravity(Gravity.CENTER_HORIZONTAL);

        if (attrs != null) {
            TypedArray a = context.obtainStyledAttributes(attrs, new int[]{android.R.attr.editable});
            inputMode = a.getBoolean(0, false);
            a.recycle();
        }

        // Hidden single-source-of-truth numeric input when in inputMode
        hiddenInput = new EditText(context);
        hiddenInput.setInputType(InputType.TYPE_CLASS_NUMBER);
        hiddenInput.setImeOptions(EditorInfo.IME_ACTION_DONE);
        hiddenInput.setFilters(new InputFilter[]{new InputFilter.LengthFilter(6)});
        hiddenInput.setBackground(null);
        hiddenInput.setCursorVisible(false);
        hiddenInput.setTextColor(0x00000000);
        hiddenInput.setHighlightColor(0x00000000);
        hiddenInput.setAlpha(0f);
        hiddenInput.setImportantForAccessibility(IMPORTANT_FOR_ACCESSIBILITY_NO);

        tileRow = new TileRow(context);
        tileRow.setOnClickListener(v -> {
            if (!inputMode) return;
            hiddenInput.requestFocus();
            hiddenInput.setSelection(hiddenInput.getText().length());
            InputMethodManager imm = (InputMethodManager) context.getSystemService(Context.INPUT_METHOD_SERVICE);
            if (imm != null) imm.showSoftInput(hiddenInput, InputMethodManager.SHOW_IMPLICIT);
        });

        copyButton = new Button(context);
        copyButton.setText("Copy code");
        copyButton.setAllCaps(false);
        copyButton.setStateListAnimator(null);
        copyButton.setBackgroundResource(R.drawable.ss51_metal_button);
        copyButton.setTextColor(ContextCompat.getColor(context, R.color.ss_text_primary));
        Typeface semi = ResourcesCompat.getFont(context, R.font.figtree_semibold);
        if (semi != null) copyButton.setTypeface(semi);
        copyButton.setTextSize(14f);
        int padH = dp(16);
        copyButton.setPadding(padH, 0, padH, 0);
        copyButton.setMinimumHeight(dp(48));
        copyButton.setMinHeight(dp(48));
        copyButton.setVisibility(GONE);
        copyButton.setOnClickListener(v -> {
            if (code.isEmpty()) return;
            v.performHapticFeedback(HapticFeedbackConstants.CONTEXT_CLICK);
            ClipboardManager cm = (ClipboardManager) context.getSystemService(Context.CLIPBOARD_SERVICE);
            if (cm != null) {
                String payload = hostIp.isEmpty()
                        ? code
                        : "IP: " + hostIp + " · Code: " + code;
                String toast = hostIp.isEmpty()
                        ? "Pairing code copied"
                        : "IP and pairing code copied";
                cm.setPrimaryClip(ClipData.newPlainText("SoundShare pairing", payload));
                Toast.makeText(context, toast, Toast.LENGTH_SHORT).show();
            }
        });

        hiddenInput.addTextChangedListener(new TextWatcher() {
            @Override public void beforeTextChanged(CharSequence s, int start, int count, int after) {}
            @Override public void onTextChanged(CharSequence s, int start, int before, int count) {}
            @Override
            public void afterTextChanged(Editable s) {
                String digits = digitsOnly(s.toString());
                if (!digits.equals(s.toString())) {
                    hiddenInput.setText(digits);
                    hiddenInput.setSelection(digits.length());
                    return;
                }
                code = digits;
                tileRow.setDigits(digits);
                updateAccessibility();
                if (digits.length() == 6 && completeListener != null) {
                    completeListener.onCodeComplete(digits);
                }
            }
        });
        hiddenInput.setOnFocusChangeListener((v, hasFocus) -> tileRow.setFocused(hasFocus));

        addView(hiddenInput, new LayoutParams(1, 1));
        addView(tileRow, new LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));
        LayoutParams copyLp = new LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        copyLp.topMargin = dp(10);
        addView(copyButton, copyLp);

        setInputMode(inputMode);
        updateAccessibility();
    }

    public void setInputMode(boolean editable) {
        this.inputMode = editable;
        hiddenInput.setVisibility(editable ? VISIBLE : GONE);
        hiddenInput.setEnabled(editable);
        tileRow.setInputMode(editable);
        tileRow.setClickable(editable);
        tileRow.setFocusable(editable);
        copyButton.setVisibility(showCopy && !editable ? VISIBLE : GONE);
        updateAccessibility();
    }

    public void setShowCopyButton(boolean show) {
        this.showCopy = show;
        copyButton.setVisibility(show && !inputMode ? VISIBLE : GONE);
    }

    /** Optional host IP so the copy button offers "Copy IP & code" and copies both together. */
    public void setHostIp(@Nullable String ip) {
        this.hostIp = ip == null ? "" : ip.trim();
        copyButton.setText(this.hostIp.isEmpty() ? "Copy code" : "Copy IP & code");
    }

    public void setOnCodeCompleteListener(@Nullable OnCodeCompleteListener listener) {
        this.completeListener = listener;
    }

    public void setCode(@Nullable String raw) {
        String digits = digitsOnly(raw);
        if (digits.equals(code)) return;
        code = digits;
        if (inputMode) {
            hiddenInput.setText(digits);
            hiddenInput.setSelection(digits.length());
        }
        tileRow.setDigits(digits);
        updateAccessibility();
    }

    public String getCode() {
        return code;
    }

    public void setError(@Nullable String errorText) {
        if (inputMode) {
            hiddenInput.setError(errorText);
            if (errorText != null) {
                tileRow.setAlertOutline(true);
            }
        }
    }

    public void clearError() {
        hiddenInput.setError(null);
        tileRow.setAlertOutline(false);
    }

    @Override
    public void setEnabled(boolean enabled) {
        super.setEnabled(enabled);
        hiddenInput.setEnabled(enabled && inputMode);
        tileRow.setEnabled(enabled);
        copyButton.setEnabled(enabled);
    }

    private void updateAccessibility() {
        if (code.isEmpty()) {
            tileRow.setContentDescription(inputMode ? "Enter 6-digit pairing code" : "Pairing code empty");
            return;
        }
        StringBuilder sb = new StringBuilder("Pairing code: ");
        for (int i = 0; i < code.length(); i++) {
            if (i == 3) sb.append(", ");
            else if (i > 0) sb.append(' ');
            sb.append(code.charAt(i));
        }
        tileRow.setContentDescription(sb.toString());
    }

    private static String digitsOnly(@Nullable String s) {
        if (s == null) return "";
        StringBuilder out = new StringBuilder(6);
        for (int i = 0; i < s.length() && out.length() < 6; i++) {
            char c = s.charAt(i);
            if (c >= '0' && c <= '9') out.append(c);
        }
        return out.toString();
    }

    private int dp(int v) {
        return Math.round(v * getResources().getDisplayMetrics().density);
    }

    private static final class TileRow extends View {
        private final Paint hostTilePaint = new Paint(Paint.ANTI_ALIAS_FLAG);
        private final Paint inputTilePaint = new Paint(Paint.ANTI_ALIAS_FLAG);
        private final Paint focusStrokePaint = new Paint(Paint.ANTI_ALIAS_FLAG);
        private final Paint alertPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
        private final Paint hostDigitPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
        private final Paint inputDigitPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
        private final RectF rect = new RectF();
        private String digits = "";
        private boolean inputMode;
        private boolean focused;
        private boolean alertOutline;

        TileRow(Context context) {
            super(context);
            hostTilePaint.setColor(ContextCompat.getColor(context, R.color.ss_pairing_tile_bg));
            inputTilePaint.setColor(ContextCompat.getColor(context, R.color.ss_surface_well));

            focusStrokePaint.setStyle(Paint.Style.STROKE);
            focusStrokePaint.setStrokeWidth(dp(2f));
            focusStrokePaint.setColor(ContextCompat.getColor(context, R.color.ss_accent_teal));

            alertPaint.setStyle(Paint.Style.STROKE);
            alertPaint.setStrokeWidth(dp(2f));
            alertPaint.setColor(ContextCompat.getColor(context, R.color.ss_alert_crimson));

            Typeface semi = ResourcesCompat.getFont(context, R.font.figtree_semibold);

            hostDigitPaint.setColor(ContextCompat.getColor(context, R.color.ss_pairing_tile_ink));
            hostDigitPaint.setTextAlign(Paint.Align.CENTER);
            if (semi != null) hostDigitPaint.setTypeface(semi);
            hostDigitPaint.setFontFeatureSettings("tnum");

            inputDigitPaint.setColor(ContextCompat.getColor(context, R.color.ss_text_primary));
            inputDigitPaint.setTextAlign(Paint.Align.CENTER);
            if (semi != null) inputDigitPaint.setTypeface(semi);
            inputDigitPaint.setFontFeatureSettings("tnum");

            setImportantForAccessibility(IMPORTANT_FOR_ACCESSIBILITY_YES);
        }

        void setDigits(String d) {
            digits = d == null ? "" : d;
            alertOutline = false;
            invalidate();
        }

        void setInputMode(boolean on) {
            inputMode = on;
            invalidate();
        }

        void setFocused(boolean f) {
            focused = f;
            invalidate();
        }

        void setAlertOutline(boolean a) {
            alertOutline = a;
            invalidate();
        }

        private float dp(float v) {
            return v * getResources().getDisplayMetrics().density;
        }

        @Override
        protected void onMeasure(int widthMeasureSpec, int heightMeasureSpec) {
            int wantW = Math.round(dp(40) * 6 + dp(6) * 4 + dp(16));
            int w = resolveSize(wantW, widthMeasureSpec);
            float avail = Math.max(0f, w - getPaddingLeft() - getPaddingRight());
            float gap = dp(6);
            float groupGap = dp(16);
            float tileW = Math.min(dp(44), Math.max(dp(28), (avail - gap * 4f - groupGap) / 6f));
            int wantH = Math.round(tileW / 0.78f) + getPaddingTop() + getPaddingBottom();
            setMeasuredDimension(w, resolveSize(Math.max(Math.round(dp(52)), wantH), heightMeasureSpec));
        }

        @Override
        protected void onDraw(Canvas c) {
            float availW = getWidth() - getPaddingLeft() - getPaddingRight();
            float h = getHeight() - getPaddingTop() - getPaddingBottom();
            if (availW <= 0 || h <= 0) return;

            float gap = dp(6);
            float groupGap = dp(16);
            float tileW = Math.min(dp(44), (availW - gap * 4f - groupGap) / 6f);
            float totalW = tileW * 6f + gap * 4f + groupGap;
            float x = getPaddingLeft() + (availW - totalW) / 2f;
            float y = getPaddingTop();
            float radius = dp(12);

            Paint tilePaint = inputMode ? inputTilePaint : hostTilePaint;
            Paint digitPaint = inputMode ? inputDigitPaint : hostDigitPaint;
            digitPaint.setTextSize(Math.min(dp(26), h * 0.50f));
            float baseline = y + h / 2f - (digitPaint.descent() + digitPaint.ascent()) / 2f;
            int activeIdx = Math.min(digits.length(), 5);

            for (int i = 0; i < 6; i++) {
                if (i == 3) x += (groupGap - gap);
                rect.set(x, y, x + tileW, y + h);
                c.drawRoundRect(rect, radius, radius, tilePaint);
                if (alertOutline) {
                    c.drawRoundRect(rect, radius, radius, alertPaint);
                } else if (inputMode && focused && i == activeIdx) {
                    c.drawRoundRect(rect, radius, radius, focusStrokePaint);
                }
                if (i < digits.length()) {
                    c.drawText(String.valueOf(digits.charAt(i)), x + tileW / 2f, baseline, digitPaint);
                }
                x += tileW + gap;
            }
        }
    }
}
