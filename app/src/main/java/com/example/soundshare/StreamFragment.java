package com.example.soundshare;

import android.content.Context;
import android.content.res.ColorStateList;
import android.graphics.Bitmap;
import android.os.Bundle;
import android.provider.Settings;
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
import android.widget.Spinner;
import android.widget.TextView;

import androidx.annotation.NonNull;
import androidx.annotation.Nullable;
import androidx.core.content.ContextCompat;
import androidx.core.widget.TextViewCompat;
import androidx.fragment.app.Fragment;
import androidx.interpolator.view.animation.FastOutSlowInInterpolator;
import androidx.recyclerview.widget.LinearLayoutManager;
import androidx.recyclerview.widget.RecyclerView;

import com.example.soundshare.ui.InlineBannerView;

public class StreamFragment extends Fragment {

    public interface StreamCallback {
        void onStartStreaming();
        void onStopStreaming();
        void onStreamTogglePlayPause();
        void onChatSend(String message);
        void onSetupQualitySpinner(Spinner spinner);
        String getDeviceIp();
        void onCopyIp();
    }

    private StreamCallback callback;

    // Views
    private ScrollView scrollStream;
    private TextView tvDeviceIp, status;
    private Button btnSend;
    private Spinner qualitySpinner;
    private InlineBannerView recentsBanner;
    private LinearLayout statsCard, chatCard, nowPlayingCard;
    private View chatHeaderRow, chatBodyContainer;
    private TextView tvChatToggle;
    private TextView tvBitrate, tvTotalSent, tvDuration;
    private TextView tvFormat, tvConnectionStatus;
    private TextView tvReceiverCount, tvLatency;
    private View statusDot, statusDotInner, chatStatusDot;
    private TextView tvChatStatus;
    private RecyclerView rvChat;
    private EditText etChatInput;
    private ImageButton btnChatSend;

    // Now Playing
    private ImageView ivStreamAlbumArt;
    private TextView tvNowPlayingTitle, tvNowPlayingSubtitle;
    private TextView tvNowPlayingElapsed, tvNowPlayingStatus;
    private View nowPlayingDot;
    private ImageButton btnPlayPause;

    private ChatAdapter chatAdapter;
    private boolean isActive = false;
    private boolean chatExpanded = true;
    private boolean userToggledChat = false;

    @Override
    public void onAttach(@NonNull Context context) {
        super.onAttach(context);
        if (context instanceof StreamCallback) {
            callback = (StreamCallback) context;
        }
    }

    @Nullable
    @Override
    public View onCreateView(@NonNull LayoutInflater inflater, @Nullable ViewGroup container,
                             @Nullable Bundle savedInstanceState) {
        return inflater.inflate(R.layout.fragment_stream, container, false);
    }

    @Override
    public void onViewCreated(@NonNull View v, @Nullable Bundle savedInstanceState) {
        super.onViewCreated(v, savedInstanceState);

        scrollStream = v.findViewById(R.id.scrollStream);
        tvDeviceIp = v.findViewById(R.id.tvDeviceIp);
        status = v.findViewById(R.id.status);
        btnSend = v.findViewById(R.id.btnSend);
        if (btnSend != null) btnSend.setBackgroundTintList(null);
        qualitySpinner = v.findViewById(R.id.qualitySpinner);
        recentsBanner = v.findViewById(R.id.streamRecentsBanner);
        statsCard = v.findViewById(R.id.statsCard);
        chatCard = v.findViewById(R.id.chatCard);
        chatHeaderRow = v.findViewById(R.id.chatHeaderRow);
        chatBodyContainer = v.findViewById(R.id.chatBodyContainer);
        tvChatToggle = v.findViewById(R.id.tvChatToggle);
        tvBitrate = v.findViewById(R.id.tvBitrate);
        tvTotalSent = v.findViewById(R.id.tvTotalSent);
        tvDuration = v.findViewById(R.id.tvDuration);
        tvFormat = v.findViewById(R.id.tvFormat);
        tvConnectionStatus = v.findViewById(R.id.tvConnectionStatus);
        tvReceiverCount = v.findViewById(R.id.tvReceiverCount);
        tvLatency = v.findViewById(R.id.tvLatency);
        statusDot = v.findViewById(R.id.statusDot);
        statusDotInner = v.findViewById(R.id.statusDotInner);
        chatStatusDot = v.findViewById(R.id.chatStatusDot);
        tvChatStatus = v.findViewById(R.id.tvChatStatus);
        rvChat = v.findViewById(R.id.rvChat);
        etChatInput = v.findViewById(R.id.etChatInput);
        btnChatSend = v.findViewById(R.id.btnChatSend);

        nowPlayingCard = v.findViewById(R.id.nowPlayingCard);
        ivStreamAlbumArt = v.findViewById(R.id.ivStreamAlbumArt);
        tvNowPlayingTitle = v.findViewById(R.id.tvNowPlayingTitle);
        tvNowPlayingSubtitle = v.findViewById(R.id.tvNowPlayingSubtitle);
        tvNowPlayingElapsed = v.findViewById(R.id.tvNowPlayingElapsed);
        tvNowPlayingStatus = v.findViewById(R.id.tvNowPlayingStatus);
        nowPlayingDot = v.findViewById(R.id.nowPlayingDot);
        btnPlayPause = v.findViewById(R.id.btnPlayPause);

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
        btnSend.setOnClickListener(btn -> {
            animateButtonPress(btnSend);
            if (callback == null) return;
            if (isActive) {
                callback.onStopStreaming();
            } else {
                callback.onStartStreaming();
            }
        });

        if (btnPlayPause != null) {
            btnPlayPause.setOnClickListener(btn -> {
                if (getContext() != null && SettingsFragment.isHapticFeedback(getContext())) {
                    btn.performHapticFeedback(HapticFeedbackConstants.CONTEXT_CLICK);
                }
                animateButtonPress(btnPlayPause);
                if (callback != null) callback.onStreamTogglePlayPause();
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
            if (hasFocus && scrollStream != null && chatCard != null) {
                scrollStream.postDelayed(() -> {
                    if (isAdded() && scrollStream != null && chatCard != null) {
                        scrollStream.smoothScrollTo(0, chatCard.getBottom());
                    }
                }, 180);
            }
        });

        View ipCard = v.findViewById(R.id.ipCardContainer);
        if (ipCard != null) {
            ipCard.setOnClickListener(card -> {
                animateButtonPress(ipCard);
                if (callback != null) callback.onCopyIp();
            });
        }

        // Setup spinner via activity
        if (callback != null) {
            callback.onSetupQualitySpinner(qualitySpinner);
            String ip = callback.getDeviceIp();
            if (ip != null) tvDeviceIp.setText(ip);
        }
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

    @Nullable
    public Spinner getQualitySpinner() {
        return qualitySpinner;
    }

    public void setDeviceIp(String ip) {
        if (tvDeviceIp != null) tvDeviceIp.setText(ip);
    }

    public void setStatus(String s) {
        if (status != null) status.setText(s);
    }

    public void showStreamingUI(String sampleRate, String format) {
        if (getView() == null) return;
        isActive = true;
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
        btnSend.setText("Stop streaming");
        btnSend.setBackgroundTintList(null);
        btnSend.setBackgroundResource(R.drawable.bg_button_red);
        btnSend.setTextColor(stopInk);
        btnSend.setCompoundDrawablesRelativeWithIntrinsicBounds(R.drawable.ic_stop, 0, 0, 0);
        TextViewCompat.setCompoundDrawableTintList(btnSend, ColorStateList.valueOf(stopInk));

        qualitySpinner.setEnabled(false);
        tvFormat.setText(format);
        tvLatency.setText("Waiting…");
        tvBitrate.setText("0 kbps");
        tvTotalSent.setText("0 KB");
        tvDuration.setText("00:00");
        tvReceiverCount.setText("0");
        tvConnectionStatus.setText("Waiting for receivers…");
        tvConnectionStatus.setTextColor(
                ContextCompat.getColor(requireContext(), R.color.ss_warning_ink));
        updateDot(statusDot, R.color.accent_orange);
        updateDot(statusDotInner, R.color.accent_orange);
        updateDot(chatStatusDot, R.color.accent_orange);
        tvChatStatus.setText("Listening…");
        tvChatStatus.setTextColor(
                ContextCompat.getColor(requireContext(), R.color.ss_warning_ink));
        chatAdapter.clear();
        addSystemMessage("Chat server started. Waiting for connections.");
    }

    public void resetUI() {
        if (getView() == null) return;
        isActive = false;

        if (recentsBanner != null) recentsBanner.hide();

        animateFadeOut(statsCard);
        animateFadeOut(chatCard);
        if (nowPlayingCard != null) animateFadeOut(nowPlayingCard);
        if (ivStreamAlbumArt != null) {
            ivStreamAlbumArt.setImageResource(R.drawable.ic_music_note);
            ivStreamAlbumArt.setScaleType(ImageView.ScaleType.CENTER_INSIDE);
            int pad = dpToPx(16);
            ivStreamAlbumArt.setPadding(pad, pad, pad, pad);
        }

        int onAction = ContextCompat.getColor(requireContext(), R.color.ss_accent_teal_ink);
        btnSend.setText("Start streaming");
        btnSend.setBackgroundTintList(null);
        btnSend.setBackgroundResource(R.drawable.bg_button_green);
        btnSend.setTextColor(onAction);
        btnSend.setCompoundDrawablesRelativeWithIntrinsicBounds(R.drawable.ic_stream, 0, 0, 0);
        TextViewCompat.setCompoundDrawableTintList(btnSend, ColorStateList.valueOf(onAction));

        qualitySpinner.setEnabled(true);
        updateDot(statusDot, R.color.accent_orange);
        updateDot(statusDotInner, R.color.accent_orange);
    }

    public void updateStats(String bitrate, String total, String duration,
                            String sampleRate, String format, String latency, String receivers) {
        if (getView() == null) return;
        tvBitrate.setText(bitrate);
        tvTotalSent.setText(total);
        tvDuration.setText(duration);
        if (format != null) tvFormat.setText(format);
        if (latency != null) tvLatency.setText(latency);
        if (receivers != null) tvReceiverCount.setText(receivers);
    }

    public void updateConnectionStatus(String text, int colorRes) {
        if (getView() == null) return;
        tvConnectionStatus.setText(text);
        tvConnectionStatus.setTextColor(
                ContextCompat.getColor(requireContext(), resolveStatusColor(colorRes)));
        updateDot(statusDot, colorRes);
        updateDot(statusDotInner, colorRes);
    }

    public void updateLatency(String lat) {
        if (tvLatency != null) tvLatency.setText(lat);
    }

    public void updateReceiverCount(String count) {
        if (tvReceiverCount != null) tvReceiverCount.setText(count);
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
        if (ivStreamAlbumArt != null) {
            if (albumArt != null) {
                ivStreamAlbumArt.setImageBitmap(albumArt);
                ivStreamAlbumArt.setScaleType(ImageView.ScaleType.CENTER_CROP);
                ivStreamAlbumArt.setPadding(0, 0, 0, 0);
            } else {
                ivStreamAlbumArt.setImageResource(R.drawable.ic_music_note);
                ivStreamAlbumArt.setScaleType(ImageView.ScaleType.CENTER_INSIDE);
                int pad = dpToPx(16);
                ivStreamAlbumArt.setPadding(pad, pad, pad, pad);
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
        if (btnPlayPause != null) {
            btnPlayPause.setImageResource(paused ? R.drawable.ic_play : R.drawable.ic_pause);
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
