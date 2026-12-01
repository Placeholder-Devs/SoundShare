package com.example.soundshare.ui;

import android.content.Context;
import android.util.AttributeSet;
import android.view.LayoutInflater;
import android.widget.Button;
import android.widget.FrameLayout;
import android.widget.LinearLayout;
import android.widget.TextView;

import androidx.annotation.NonNull;
import androidx.annotation.Nullable;
import androidx.core.content.ContextCompat;

import com.example.soundshare.R;

/**
 * Reusable two-tier inline notice, warning &amp; error banner (plan.md Phase 1, uiux_skill.md §6.4).
 *
 * <ul>
 *   <li>{@link #TONE_INFO} / {@link #TONE_DEEP}: calm neutral surface well.</li>
 *   <li>{@link #TONE_WARNING}: Champagne Brass ({@code ss_warning_surface} / {@code ss_warning_ink}).</li>
 *   <li>{@link #TONE_ERROR} / {@link #TONE_ALERT}: Broadcast Crimson / Studio Oxblood
 *       ({@code ss_stop_surface} / {@code ss_stop_ink}).</li>
 * </ul>
 */
public class InlineBannerView extends FrameLayout {

    public static final int TONE_INFO = 0;
    public static final int TONE_DEEP = 1;
    public static final int TONE_ALERT = 2;
    public static final int TONE_WARNING = 3;
    public static final int TONE_ERROR = 4;

    private final LinearLayout root;
    private final TextView messageView;
    private final TextView diagnosticView;
    private final Button actionButton;
    private final Button dismissButton;

    public InlineBannerView(@NonNull Context context) {
        this(context, null);
    }

    public InlineBannerView(@NonNull Context context, @Nullable AttributeSet attrs) {
        super(context, attrs);
        LayoutInflater.from(context).inflate(R.layout.ss_inline_banner, this, true);
        root = findViewById(R.id.bannerRoot);
        messageView = findViewById(R.id.bannerMessage);
        diagnosticView = findViewById(R.id.bannerDiagnostic);
        actionButton = findViewById(R.id.bannerAction);
        dismissButton = findViewById(R.id.bannerDismiss);
    }

    public void show(@NonNull CharSequence message) {
        show(message, null, TONE_INFO, null, null, false);
    }

    public void show(@NonNull CharSequence message, @Nullable CharSequence diagnostic, int tone) {
        show(message, diagnostic, tone, null, null, false);
    }

    public void show(@NonNull CharSequence message,
                     @Nullable CharSequence diagnostic,
                     int tone,
                     @Nullable CharSequence actionLabel,
                     @Nullable OnClickListener onAction,
                     boolean dismissible) {
        setVisibility(VISIBLE);
        messageView.setText(message);

        int inkColor;
        int subInkColor;
        if (tone == TONE_WARNING) {
            root.setBackgroundResource(R.drawable.ss_banner_warning);
            inkColor = ContextCompat.getColor(getContext(), R.color.ss_warning_ink);
            subInkColor = inkColor;
        } else if (tone == TONE_ALERT || tone == TONE_ERROR) {
            root.setBackgroundResource(R.drawable.ss_banner_error);
            inkColor = ContextCompat.getColor(getContext(), R.color.ss_stop_ink);
            subInkColor = inkColor;
        } else if (tone == TONE_DEEP) {
            root.setBackgroundResource(R.drawable.ss_well_deep);
            inkColor = ContextCompat.getColor(getContext(), R.color.ss_text_primary);
            subInkColor = ContextCompat.getColor(getContext(), R.color.ss_text_body);
        } else {
            root.setBackgroundResource(R.drawable.ss_well_surface2);
            inkColor = ContextCompat.getColor(getContext(), R.color.ss_text_primary);
            subInkColor = ContextCompat.getColor(getContext(), R.color.ss_text_body);
        }

        messageView.setTextColor(inkColor);
        diagnosticView.setTextColor(subInkColor);
        dismissButton.setTextColor(subInkColor);

        if (diagnostic != null && diagnostic.length() > 0) {
            diagnosticView.setText(diagnostic);
            diagnosticView.setVisibility(VISIBLE);
        } else {
            diagnosticView.setVisibility(GONE);
        }

        if (actionLabel != null && actionLabel.length() > 0 && onAction != null) {
            actionButton.setText(actionLabel);
            actionButton.setOnClickListener(onAction);
            actionButton.setVisibility(VISIBLE);
        } else {
            actionButton.setOnClickListener(null);
            actionButton.setVisibility(GONE);
        }

        if (dismissible) {
            dismissButton.setVisibility(VISIBLE);
            dismissButton.setOnClickListener(v -> hide());
        } else {
            dismissButton.setVisibility(GONE);
            dismissButton.setOnClickListener(null);
        }
    }

    public void hide() {
        setVisibility(GONE);
    }
}
