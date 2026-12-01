package com.example.soundshare.ui;

import android.content.Context;
import android.content.SharedPreferences;
import android.os.Handler;
import android.os.Looper;
import android.util.AttributeSet;
import android.view.LayoutInflater;
import android.widget.Button;
import android.widget.EditText;
import android.widget.LinearLayout;
import android.widget.TextView;

import androidx.annotation.NonNull;
import androidx.annotation.Nullable;
import androidx.core.content.ContextCompat;
import androidx.core.content.res.ResourcesCompat;

import com.example.soundshare.R;

import java.util.List;

/**
 * Unified local-network Discovery &amp; Connection panel (plan.md Phase 1, uiux_skill.md §5).
 *
 * <p>Provides:
 * <ul>
 *   <li>Scan button + discovered hosts list (single tap fills IP and advances).</li>
 *   <li>4-second empty-scan troubleshooting banner explaining Wi-Fi / client isolation.</li>
 *   <li>Secondary / collapsible Manual IP field with recent IP autofill.</li>
 *   <li>Optional 6-digit {@link PairingCodeView} input for authenticated modes.</li>
 * </ul>
 */
public class ConnectPanelView extends LinearLayout {

    public static final class HostEntry {
        public final String name;
        public final String ip;
        public final boolean compatible;

        public HostEntry(String name, String ip, boolean compatible) {
            this.name = name == null ? "" : name;
            this.ip = ip == null ? "" : ip;
            this.compatible = compatible;
        }
    }

    private static final String PREFS = "soundshare_connect_prefs";
    private static final String KEY_RECENT_IP = "recent_host_ip";
    private static final long EMPTY_SCAN_TIMEOUT_MS = 4000L;

    private final Button scanButton;
    private final LinearLayout discoveredList;
    private final InlineBannerView emptyBanner;
    private final Button manualToggle;
    private final LinearLayout manualRow;
    private final EditText ipInput;
    private final LinearLayout codeBlock;
    private final PairingCodeView pairingCode;

    private final Handler main = new Handler(Looper.getMainLooper());
    private boolean manualOpen;
    private boolean scanPending;
    private Runnable onScanAction;

    private final Runnable emptyScanTimeout;

    public ConnectPanelView(@NonNull Context context) {
        this(context, null);
    }

    public ConnectPanelView(@NonNull Context context, @Nullable AttributeSet attrs) {
        super(context, attrs);
        setOrientation(VERTICAL);
        LayoutInflater.from(context).inflate(R.layout.ss_connect_panel, this, true);

        scanButton = findViewById(R.id.cpScanButton);
        discoveredList = findViewById(R.id.cpDiscoveredList);
        emptyBanner = findViewById(R.id.cpEmptyBanner);
        manualToggle = findViewById(R.id.cpManualToggle);
        manualRow = findViewById(R.id.cpManualRow);
        ipInput = findViewById(R.id.cpIpInput);
        codeBlock = findViewById(R.id.cpCodeBlock);
        pairingCode = findViewById(R.id.cpPairingCode);
        pairingCode.setInputMode(true);

        emptyScanTimeout = () -> {
            if (!scanPending) return;
            scanPending = false;
            scanButton.setText("Find hosts on Wi-Fi");
            if (discoveredList.getChildCount() == 0) {
                emptyBanner.show(
                        "No hosts found on this Wi-Fi. Make sure both phones share the same network or hotspot, and that Wi-Fi client isolation is off.",
                        null,
                        InlineBannerView.TONE_WARNING,
                        "Enter IP",
                        v -> openManualIp(),
                        false);
            }
        };

        String recent = loadRecentIp();
        if (!recent.isEmpty()) {
            ipInput.setText(recent);
            manualOpen = true;
            renderManualVisibility();
        }

        manualToggle.setOnClickListener(v -> openManualIp());
        scanButton.setOnClickListener(v -> triggerScan());
    }

    public void setRequiresPairingCode(boolean required) {
        codeBlock.setVisibility(required ? VISIBLE : GONE);
    }

    public void setOnScanListener(@Nullable Runnable listener) {
        this.onScanAction = listener;
    }

    public void triggerScan() {
        emptyBanner.hide();
        scanPending = true;
        scanButton.setText("Scanning…");
        main.removeCallbacks(emptyScanTimeout);
        main.postDelayed(emptyScanTimeout, EMPTY_SCAN_TIMEOUT_MS);
        if (onScanAction != null) onScanAction.run();
    }

    public void showDiscoveredHosts(@Nullable List<HostEntry> hosts) {
        discoveredList.removeAllViews();
        if (hosts == null || hosts.isEmpty()) {
            discoveredList.setVisibility(GONE);
            return;
        }
        scanPending = false;
        main.removeCallbacks(emptyScanTimeout);
        scanButton.setText("Find hosts on Wi-Fi");
        emptyBanner.hide();
        discoveredList.setVisibility(VISIBLE);

        for (HostEntry h : hosts) {
            LinearLayout row = new LinearLayout(getContext());
            row.setOrientation(HORIZONTAL);
            row.setGravity(android.view.Gravity.CENTER_VERTICAL);
            row.setBackgroundResource(R.drawable.ss51_metal_button);
            row.setMinimumHeight(Math.round(48 * getResources().getDisplayMetrics().density));
            int padH = Math.round(14 * getResources().getDisplayMetrics().density);
            int padV = Math.round(10 * getResources().getDisplayMetrics().density);
            row.setPadding(padH, padV, padH, padV);
            row.setEnabled(h.compatible);

            TextView name = new TextView(getContext());
            name.setText(h.name.isEmpty() ? "SoundShare host" : h.name);
            name.setTextColor(ContextCompat.getColor(getContext(),
                    h.compatible ? R.color.ss_text_primary : R.color.ss_text_hint));
            name.setTextSize(14f);
            name.setTypeface(ResourcesCompat.getFont(getContext(), R.font.figtree_semibold));
            row.addView(name, new LayoutParams(0, LayoutParams.WRAP_CONTENT, 1f));

            TextView ip = new TextView(getContext());
            ip.setText(h.ip);
            ip.setTextColor(ContextCompat.getColor(getContext(), R.color.ss_text_body));
            ip.setTextSize(13f);
            ip.setTypeface(ResourcesCompat.getFont(getContext(), R.font.figtree_medium));
            ip.setFontFeatureSettings("tnum");
            row.addView(ip);

            row.setOnClickListener(v -> {
                setIp(h.ip);
                if (codeBlock.getVisibility() == VISIBLE) {
                    pairingCode.requestFocus();
                }
            });

            LayoutParams lp = new LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT);
            lp.topMargin = Math.round(6 * getResources().getDisplayMetrics().density);
            discoveredList.addView(row, lp);
        }
    }

    public void notifyScanFinishedEmpty() {
        scanPending = false;
        main.removeCallbacks(emptyScanTimeout);
        scanButton.setText("Find hosts on Wi-Fi");
        if (discoveredList.getChildCount() == 0) {
            emptyBanner.show(
                    "No hosts found on this Wi-Fi. Make sure both phones share the same network or hotspot, and that Wi-Fi client isolation is off.",
                    null,
                    InlineBannerView.TONE_WARNING,
                    "Enter IP",
                    v -> openManualIp(),
                    false);
        }
    }

    public void openManualIp() {
        manualOpen = true;
        renderManualVisibility();
        ipInput.requestFocus();
    }

    private void renderManualVisibility() {
        boolean show = manualOpen || ipInput.getText().length() > 0;
        manualRow.setVisibility(show ? VISIBLE : GONE);
        manualToggle.setVisibility(show ? GONE : VISIBLE);
    }

    public void setIp(@Nullable String ip) {
        String clean = ip == null ? "" : ip.trim();
        ipInput.setText(clean);
        if (!clean.isEmpty()) {
            saveRecentIp(clean);
            manualOpen = true;
            renderManualVisibility();
        }
    }

    public String getIp() {
        return ipInput.getText().toString().trim();
    }

    public EditText getIpEditText() {
        return ipInput;
    }

    public PairingCodeView getPairingCodeView() {
        return pairingCode;
    }

    public String getCode() {
        return pairingCode.getCode();
    }

    public void saveRecentIp(@NonNull String ip) {
        if (ip.trim().isEmpty()) return;
        SharedPreferences prefs = getContext().getSharedPreferences(PREFS, Context.MODE_PRIVATE);
        prefs.edit().putString(KEY_RECENT_IP, ip.trim()).apply();
    }

    private String loadRecentIp() {
        SharedPreferences prefs = getContext().getSharedPreferences(PREFS, Context.MODE_PRIVATE);
        return prefs.getString(KEY_RECENT_IP, "");
    }

    @Override
    public void setEnabled(boolean enabled) {
        super.setEnabled(enabled);
        scanButton.setEnabled(enabled);
        manualToggle.setEnabled(enabled);
        ipInput.setEnabled(enabled);
        pairingCode.setEnabled(enabled);
    }

    @Override
    protected void onDetachedFromWindow() {
        main.removeCallbacks(emptyScanTimeout);
        super.onDetachedFromWindow();
    }
}
