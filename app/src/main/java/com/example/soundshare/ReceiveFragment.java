package com.example.soundshare;

import android.content.Context;
import android.content.res.ColorStateList;
import android.graphics.Bitmap;
import android.os.Bundle;
import android.provider.Settings;
import android.text.Editable;
import android.text.TextWatcher;
import android.view.HapticFeedbackConstants;
import android.view.LayoutInflater;
import android.view.View;
import android.view.ViewGroup;
import android.view.inputmethod.EditorInfo;
import android.widget.Button;
import android.widget.EditText;
import android.widget.ImageButton;
import android.widget.ImageView;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.TextView;

import androidx.annotation.NonNull;
import androidx.annotation.Nullable;
import androidx.core.content.ContextCompat;
import androidx.core.widget.TextViewCompat;
import androidx.fragment.app.Fragment;
import androidx.interpolator.view.animation.FastOutSlowInInterpolator;
import androidx.recyclerview.widget.LinearLayoutManager;
import androidx.recyclerview.widget.RecyclerView;

import com.example.soundshare.ui.ConnectPanelView;
import com.example.soundshare.ui.InlineBannerView;

import java.util.Collections;
import java.util.Locale;

public class ReceiveFragment extends Fragment {

    public interface ReceiveCallback {
        void onStartReceiving(String ip);
        void onStopReceiving();
        void onScanForStreamHost();
        void onReceiveTogglePlayPause();
        void onReceiveSkipPrev();
        void onReceiveSkipNext();
        void onChatSend(String message);
    }

    private ReceiveCallback callback;

    // Views
    private ScrollView scrollReceive;
    private ConnectPanelView connectPanel;
    private TextView status;
    private Button btnReceive;
    private InlineBannerView recentsBanner;
    private LinearLayout statsCard, nowPlayingCard, chatCard;
    private View chatHeaderRow, chatBodyContainer;
    private TextView tvChatToggle;
    private TextView tvBitrate, tvTotalSent, tvDuration;
    private TextView tvSampleRate, tvFormat, tvConnectionStatus;
    private TextView tvLatency;
    private View statusDot, statusDotInner, chatStatusDot;
    private TextView tvChatStatus;
    private RecyclerView rvChat;
    private EditText etChatInput;
    private ImageButton btnChatSend;

    // Now Playing
    private ImageView ivReceiveAlbumArt;
    private TextView tvNowPlayingTitle, tvNowPlayingSubtitle;
    private TextView tvNowPlayingElapsed, tvNowPlayingStatus;
    private View nowPlayingDot;
    private ImageButton btnPlayPause, btnPlayPauseMini, btnSkipPrev, btnSkipNext;

    private ChatAdapter chatAdapter;
    private boolean isActive = false;
    private boolean scanPending = false;
    private boolean chatExpanded = true;
    private boolean userToggledChat = false;

    @Override
    public void onAttach(@NonNull Context context) {
        super.onAttach(context);
        if (context instanceof ReceiveCallback) {
            callback = (ReceiveCallback) context;
        }
    }

    @Nullable
    @Override
    public View onCreateView(@NonNull LayoutInflater inflater, @Nullable ViewGroup container,
                             @Nullable Bundle savedInstanceState) {
        return inflater.inflate(R.layout.fragment_receive, container, false);
    }

    @Override
    public void onViewCreated(@NonNull View v, @Nullable Bundle savedInstanceState) {
        super.onViewCreated(v, savedInstanceState);

        scrollReceive = v.findViewById(R.id.scrollReceive);
        connectPanel = v.findViewById(R.id.receiveConnectPanel);
        status = v.findViewById(R.id.status);
        btnReceive = v.findViewById(R.id.btnReceive);
        if (btnReceive != null) btnReceive.setBackgroundTintList(null);
        recentsBanner = v.findViewById(R.id.receiveRecentsBanner);

        if (connectPanel != null) {
            connectPanel.setRequiresPairingCode(false);
            connectPanel.setOnScanListener(() -> {
                scanPending = true;
                if (callback != null) callback.onScanForStreamHost();
            });
            EditText cpIp = connectPanel.getIpEditText();
            if (cpIp != null) {
                cpIp.addTextChangedListener(new TextWatcher() {
                    @Override
                    public void beforeTextChanged(CharSequence s, int start, int count, int after) {}

                    @Override
                    public void onTextChanged(CharSequence s, int start, int before, int count) {}

                    @Override
                    public void afterTextChanged(Editable s) {
                        cpIp.setError(null);
                    }
                });
                cpIp.setOnEditorActionListener((tv, actionId, event) -> {
                    if (actionId == EditorInfo.IME_ACTION_GO || actionId == EditorInfo.IME_ACTION_DONE) {
                        if (!isActive && callback != null) {
                            String ip = getIpInput();
                            if (!ip.isEmpty()) {
                                connectPanel.saveRecentIp(ip);
                                callback.onStartReceiving(ip);
                            }
                        }
                        return true;
                    }
                    return false;
                });
            }
        }

        statsCard = v.findViewById(R.id.statsCard);
        chatCard = v.findViewById(R.id.chatCard);
        chatHeaderRow = v.findViewById(R.id.chatHeaderRow);
        chatBodyContainer = v.findViewById(R.id.chatBodyContainer);
        tvChatToggle = v.findViewById(R.id.tvChatToggle);
        tvBitrate = v.findViewById(R.id.tvBitrate);
        tvTotalSent = v.findViewById(R.id.tvTotalSent);
        tvDuration = v.findViewById(R.id.tvDuration);
        tvSampleRate = v.findViewById(R.id.tvSampleRate);
        tvFormat = v.findViewById(R.id.tvFormat);
        tvConnectionStatus = v.findViewById(R.id.tvConnectionStatus);
        tvLatency = v.findViewById(R.id.tvLatency);
        statusDot = v.findViewById(R.id.statusDot);
        statusDotInner = v.findViewById(R.id.statusDotInner);
        chatStatusDot = v.findViewById(R.id.chatStatusDot);
        tvChatStatus = v.findViewById(R.id.tvChatStatus);
        rvChat = v.findViewById(R.id.rvChat);
        etChatInput = v.findViewById(R.id.etChatInput);
        btnChatSend = v.findViewById(R.id.btnChatSend);

        nowPlayingCard = v.findViewById(R.id.nowPlayingCard);
        ivReceiveAlbumArt = v.findViewById(R.id.ivReceiveAlbumArt);
        tvNowPlayingTitle = v.findViewById(R.id.tvNowPlayingTitle);
        tvNowPlayingSubtitle = v.findViewById(R.id.tvNowPlayingSubtitle);
        tvNowPlayingElapsed = v.findViewById(R.id.tvNowPlayingElapsed);
        tvNowPlayingStatus = v.findViewById(R.id.tvNowPlayingStatus);
        nowPlayingDot = v.findViewById(R.id.nowPlayingDot);
        btnPlayPause = v.findViewById(R.id.btnPlayPause);
        btnPlayPauseMini = v.findViewById(R.id.btnPlayPauseMini);
        btnSkipPrev = v.findViewById(R.id.btnSkipPrev);
        btnSkipNext = v.findViewById(R.id.btnSkipNext);

        // Chat setup
        chatAdapter = new ChatAdapter();
        rvChat.setLayoutManager(new LinearLayoutManager(requireContext()));
        rvChat.setAdapter(chatAdapter);
        applyChatExpanded(true);

        if (chatHeaderRow != null) {
            chatHeaderRow.setOnClickListener(header -> {
                if (getContext() != null && SettingsFragment.isHapticFeedback(getContext())) {
                    header.performHapticFeedback(HapticFeedbackConstants.CLOCK_TICK);
                }
                userToggledChat = true;
                applyChatExpanded(!chatExpanded);
            });
        }

        // Button listeners with press feedback
        btnReceive.setOnClickListener(btn -> {
            animateButtonPress(btnReceive);
            if (callback == null) return;
            if (isActive) {
                callback.onStopReceiving();
            } else {
                String ip = getIpInput();
                if (ip.isEmpty()) {
                    if (connectPanel != null) {
                        connectPanel.openManualIp();
                        connectPanel.getIpEditText().setError("Enter host IP");
                    }
                    setStatus("Enter streamer IP address");
                    return;
                }
                if (connectPanel != null) connectPanel.saveRecentIp(ip);
                callback.onStartReceiving(ip);
            }
        });

        if (btnPlayPause != null) {
            btnPlayPause.setOnClickListener(btn -> {
                if (getContext() != null && SettingsFragment.isHapticFeedback(getContext())) {
                    btn.performHapticFeedback(HapticFeedbackConstants.CONTEXT_CLICK);
                }
                animateButtonPress(btnPlayPause);
                if (callback != null) callback.onReceiveTogglePlayPause();
            });
        }

        if (btnPlayPauseMini != null) {
            btnPlayPauseMini.setOnClickListener(btn -> {
                if (getContext() != null && SettingsFragment.isHapticFeedback(getContext())) {
                    btn.performHapticFeedback(HapticFeedbackConstants.CONTEXT_CLICK);
                }
                animateButtonPress(btnPlayPauseMini);
                if (callback != null) callback.onReceiveTogglePlayPause();
            });
        }

        if (btnSkipPrev != null) {
            btnSkipPrev.setOnClickListener(btn -> {
                animateButtonPress(btnSkipPrev);
                if (callback != null) callback.onReceiveSkipPrev();
            });
        }

        if (btnSkipNext != null) {
            btnSkipNext.setOnClickListener(btn -> {
                animateButtonPress(btnSkipNext);
                if (callback != null) callback.onReceiveSkipNext();
            });
        }

        btnChatSend.setOnClickListener(btn -> {
            animateButtonPress(btnChatSend);
            sendChat();
        });

        etChatInput.setOnEditorActionListener((tv, actionId, event) -> {
            if (actionId == EditorInfo.IME_ACTION_SEND) {
                sendChat();
                return true;
            }
            return false;
        });

        etChatInput.setOnFocusChangeListener((view, hasFocus) -> {
            if (hasFocus && scrollReceive != null && chatCard != null) {
                scrollReceive.postDelayed(() -> {
                    if (isAdded() && scrollReceive != null && chatCard != null) {
                        scrollReceive.smoothScrollTo(0, chatCard.getBottom());
                    }
                }, 180);
            }
        });
    }

    @Override
    public void onDestroyView() {
        scanPending = false;
        super.onDestroyView();
    }

    private void applyChatExpanded(boolean expanded) {
        chatExpanded = expanded;
        if (chatBodyContainer != null) {
            chatBodyContainer.setVisibility(expanded ? View.VISIBLE : View.GONE);
        }
        if (tvChatToggle != null) {
            tvChatToggle.setText(expanded ? "Hide" : "Show");
        }
    }

    private void sendChat() {
        String msg = etChatInput.getText().toString().trim();
        if (!msg.isEmpty() && callback != null) {
            callback.onChatSend(msg);
            etChatInput.setText("");
        }
    }

    // ===== ANIMATION HELPERS =====

    private boolean animationsEnabled() {
        if (getContext() == null) return false;
        float scale = Settings.Global.getFloat(
                getContext().getContentResolver(),
                Settings.Global.ANIMATOR_DURATION_SCALE,
                1f);
        return scale > 0f;
    }

    private int dpToPx(int dp) {
        return Math.round(dp * getResources().getDisplayMetrics().density);
    }

    private void animateButtonPress(View view) {
        if (getContext() != null && SettingsFragment.isHapticFeedback(getContext())) {
            view.performHapticFeedback(HapticFeedbackConstants.VIRTUAL_KEY);
        }
        if (!animationsEnabled()) return;
        view.animate()
                .scaleX(0.96f).scaleY(0.96f)
                .setDuration(70)
                .withEndAction(() ->
                        view.animate()
                                .scaleX(1f).scaleY(1f)
                                .setDuration(140)
                                .setInterpolator(new FastOutSlowInInterpolator())
                                .start())
                .start();
    }

    private void animateSlideUp(View view, long delayMs) {
        view.animate().cancel();
        if (!animationsEnabled()) {
            view.setTranslationY(0f);
            view.setAlpha(1f);
            view.setVisibility(View.VISIBLE);
            return;
        }
        view.setTranslationY(24f);
        view.setAlpha(0f);
        view.setVisibility(View.VISIBLE);
        view.animate()
                .translationY(0f)
                .alpha(1f)
                .setDuration(190)
                .setStartDelay(delayMs)
                .setInterpolator(new FastOutSlowInInterpolator())
                .start();
    }

    private void animateFadeOut(View view) {
        view.animate().cancel();
        if (!animationsEnabled() || view.getVisibility() != View.VISIBLE) {
            view.setVisibility(View.GONE);
            return;
        }
        view.animate()
                .translationY(12f)
                .alpha(0f)
                .setDuration(150)
                .setInterpolator(new FastOutSlowInInterpolator())
                .withEndAction(() -> {
                    view.setVisibility(View.GONE);
                    view.setTranslationY(0f);
                    view.setAlpha(1f);
                })
                .start();
    }

    // ===== PUBLIC UPDATE METHODS (called by MainActivity) =====

    public void setStatus(String s) {
        if (!isActive && scanPending && connectPanel != null && s != null) {
            String lower = s.toLowerCase(Locale.US);
            if (lower.contains("no ") && lower.contains("found")) {
                scanPending = false;
                connectPanel.notifyScanFinishedEmpty();
            }
        }
        if (status != null) status.setText(s);
    }

    public String getIpInput() {
        return connectPanel != null ? connectPanel.getIp() : "";
    }

    public void setIpInput(String ip) {
        if (connectPanel == null) return;
        String clean = ip == null ? "" : ip.trim();
        connectPanel.setIp(clean);
        if (scanPending && !clean.isEmpty()) {
            scanPending = false;
            connectPanel.showDiscoveredHosts(Collections.singletonList(
                    new ConnectPanelView.HostEntry("Stream host", clean, true)));
        }
    }

    public void showReceivingUI() {
        if (getView() == null) return;
        isActive = true;
        scanPending = false;
        userToggledChat = false;
        applyChatExpanded(true);

        if (recentsBanner != null) {
            recentsBanner.show(
                    "Keep SoundShare in Recents to preserve your active audio session.",
                    null,
                    InlineBannerView.TONE_DEEP);
        }

        animateSlideUp(statsCard, 0);
        animateSlideUp(chatCard, 60);

        int stopInk = ContextCompat.getColor(requireContext(), R.color.ss_stop_ink);
        btnReceive.setText("Stop receiving");
        btnReceive.setBackgroundTintList(null);
        btnReceive.setBackgroundResource(R.drawable.bg_button_red);
        btnReceive.setTextColor(stopInk);
        btnReceive.setCompoundDrawablesRelativeWithIntrinsicBounds(R.drawable.ic_stop, 0, 0, 0);
        TextViewCompat.setCompoundDrawableTintList(btnReceive, ColorStateList.valueOf(stopInk));

        if (connectPanel != null) connectPanel.setEnabled(false);
        tvSampleRate.setText("—");
        tvFormat.setText("—");
        tvLatency.setText("Waiting…");
        tvBitrate.setText("0 kbps");
        tvTotalSent.setText("0 KB");
        tvDuration.setText("00:00");
        tvConnectionStatus.setText("Waiting for sender…");
        tvConnectionStatus.setTextColor(
                ContextCompat.getColor(requireContext(), R.color.ss_warning_ink));
        updateDot(statusDot, R.color.accent_orange);
        updateDot(statusDotInner, R.color.accent_orange);
        updateDot(chatStatusDot, R.color.accent_orange);
        tvChatStatus.setText("Connecting…");
        tvChatStatus.setTextColor(
                ContextCompat.getColor(requireContext(), R.color.ss_warning_ink));
        chatAdapter.clear();
        addSystemMessage("Connecting to sender…");
    }

    public void updateReceivingUI(String sampleRate, String format, String ip) {
        if (getView() == null) return;
        if (sampleRate != null) tvSampleRate.setText(sampleRate);
        if (format != null) tvFormat.setText(format);
        if (ip != null && tvConnectionStatus != null) {
            tvConnectionStatus.setText("Connected to " + ip);
            tvConnectionStatus.setTextColor(
                    ContextCompat.getColor(requireContext(), R.color.ss_accent_teal_text));
            updateDot(statusDot, R.color.accent_green);
            updateDot(statusDotInner, R.color.accent_green);
        }
    }

    public void resetUI() {
        if (getView() == null) return;
        isActive = false;

        if (recentsBanner != null) recentsBanner.hide();

        animateFadeOut(statsCard);
        animateFadeOut(chatCard);
        if (nowPlayingCard != null) animateFadeOut(nowPlayingCard);
        if (ivReceiveAlbumArt != null) {
            ivReceiveAlbumArt.setImageResource(R.drawable.ic_music_note);
            ivReceiveAlbumArt.setScaleType(ImageView.ScaleType.CENTER_INSIDE);
            int pad = dpToPx(16);
            ivReceiveAlbumArt.setPadding(pad, pad, pad, pad);
        }

        int onAction = ContextCompat.getColor(requireContext(), R.color.ss_accent_teal_ink);
        btnReceive.setText("Start receiving");
        btnReceive.setBackgroundTintList(null);
        btnReceive.setBackgroundResource(R.drawable.bg_button_green);
        btnReceive.setTextColor(onAction);
        btnReceive.setCompoundDrawablesRelativeWithIntrinsicBounds(R.drawable.ic_connect, 0, 0, 0);
        TextViewCompat.setCompoundDrawableTintList(btnReceive, ColorStateList.valueOf(onAction));

        if (connectPanel != null) connectPanel.setEnabled(true);
        updateDot(statusDot, R.color.accent_orange);
        updateDot(statusDotInner, R.color.accent_orange);
    }

    public void updateStats(String bitrate, String total, String duration, String latency) {
        if (getView() == null) return;
        tvBitrate.setText(bitrate);
        tvTotalSent.setText(total);
        tvDuration.setText(duration);
        if (latency != null) tvLatency.setText(latency);
    }

    public void updateLatency(String lat) {
        if (tvLatency != null) tvLatency.setText(lat);
    }

    // Now Playing
    public void showNowPlaying(String title, String subtitle, String device) {
        if (nowPlayingCard == null || getView() == null) return;
        animateSlideUp(nowPlayingCard, 90);
        tvNowPlayingTitle.setText(title);
        tvNowPlayingSubtitle.setText(subtitle);
        tvNowPlayingElapsed.setText("00:00");
        setPlayPauseIcon(false);
        setNowPlayingState("Live", R.color.accent_green);
    }

    public void updateNowPlayingElapsed(String elapsed) {
        if (tvNowPlayingElapsed != null) tvNowPlayingElapsed.setText(elapsed);
    }

    public void updateNowPlayingMeta(String title, String subtitle) {
        updateNowPlayingMeta(title, subtitle, null);
    }

    public void updateNowPlayingMeta(String title, String subtitle, Bitmap albumArt) {
        if (getView() == null || nowPlayingCard == null) return;
        if (title != null) tvNowPlayingTitle.setText(title);
        if (subtitle != null) tvNowPlayingSubtitle.setText(subtitle);
        if (ivReceiveAlbumArt != null) {
            if (albumArt != null) {
                ivReceiveAlbumArt.setImageBitmap(albumArt);
                ivReceiveAlbumArt.setScaleType(ImageView.ScaleType.CENTER_CROP);
                ivReceiveAlbumArt.setPadding(0, 0, 0, 0);
            } else {
                ivReceiveAlbumArt.setImageResource(R.drawable.ic_music_note);
                ivReceiveAlbumArt.setScaleType(ImageView.ScaleType.CENTER_INSIDE);
                int pad = dpToPx(16);
                ivReceiveAlbumArt.setPadding(pad, pad, pad, pad);
            }
        }
    }

    public void setNowPlayingState(String label, int colorRes) {
        if (tvNowPlayingStatus != null && getContext() != null) {
            tvNowPlayingStatus.setText(label);
            tvNowPlayingStatus.setTextColor(
                    ContextCompat.getColor(requireContext(), resolveStatusColor(colorRes)));
        }
        updateDot(nowPlayingDot, colorRes);
    }

    public void setPlayPauseIcon(boolean paused) {
        int resId = paused ? R.drawable.ic_play : R.drawable.ic_pause;
        if (btnPlayPause != null) {
            btnPlayPause.setImageResource(resId);
        }
        if (btnPlayPauseMini != null) {
            btnPlayPauseMini.setImageResource(resId);
        }
    }

    // Chat
    public void addChatMessage(ChatMessage msg) {
        if (chatAdapter != null) {
            chatAdapter.addMessage(msg);
            if (!chatExpanded && !userToggledChat && msg.getType() != ChatMessage.TYPE_SYSTEM) {
                applyChatExpanded(true);
            }
            rvChat.scrollToPosition(chatAdapter.getItemCount() - 1);
        }
    }

    public void addSystemMessage(String text) {
        addChatMessage(new ChatMessage("", text, ChatMessage.TYPE_SYSTEM));
    }

    public void updateChatStatus(String text, int colorRes) {
        if (getView() == null) return;
        tvChatStatus.setText(text);
        tvChatStatus.setTextColor(
                ContextCompat.getColor(requireContext(), resolveStatusColor(colorRes)));
        updateDot(chatStatusDot, colorRes);
    }

    public ChatAdapter getChatAdapter() { return chatAdapter; }

    private int resolveStatusColor(int colorRes) {
        if (colorRes == R.color.accent_green) return R.color.ss_accent_teal_text;
        if (colorRes == R.color.accent_red) return R.color.ss_stop_ink;
        if (colorRes == R.color.accent_orange) return R.color.ss_warning_ink;
        return colorRes;
    }

    private void updateDot(View dot, int colorRes) {
        if (dot == null || getContext() == null) return;
        int drawableRes;
        if (colorRes == R.color.accent_green) drawableRes = R.drawable.bg_status_dot_green;
        else if (colorRes == R.color.accent_red) drawableRes = R.drawable.bg_status_dot_red;
        else drawableRes = R.drawable.bg_status_dot_orange;
        dot.setBackgroundResource(drawableRes);
    }
}
