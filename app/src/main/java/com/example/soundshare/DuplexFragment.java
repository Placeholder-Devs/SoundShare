package com.example.soundshare;

import android.content.ClipData;
import android.content.ClipboardManager;
import android.content.Context;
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
import android.widget.Spinner;
import android.widget.TextView;
import android.widget.Toast;

import androidx.annotation.NonNull;
import androidx.annotation.Nullable;
import androidx.core.content.ContextCompat;
import androidx.core.content.res.ResourcesCompat;
import androidx.fragment.app.Fragment;
import androidx.interpolator.view.animation.FastOutSlowInInterpolator;
import androidx.recyclerview.widget.LinearLayoutManager;
import androidx.recyclerview.widget.RecyclerView;

import com.example.soundshare.ui.ConnectPanelView;
import com.example.soundshare.ui.InlineBannerView;

import java.util.Collections;
import java.util.Locale;

public class DuplexFragment extends Fragment {

    public interface DuplexCallback {
        void onDuplexHost();
        void onDuplexJoin(String ip);
        void onDuplexStop();
        void onScanForDuplexHost();
        void onDuplexQualityChanged(int presetIndex);
        void onDuplexChatSend(String message);
        void onDuplexTogglePlayPause();
        void onDuplexSkipPrev();
        void onDuplexSkipNext();
        /** Called from setActive(); lets the host update window flags. Default: no-op. */
        default void onDuplexActiveChanged(boolean active) {}
    }

    private DuplexCallback callback;

    // Views
    private ScrollView scrollDuplex;
    private View ipCardContainer;
    private TextView tvDeviceIp;
    private ConnectPanelView connectPanel;
    private InlineBannerView recentsBanner;
    private View actionRow;
    private Button btnHost, btnJoin, btnStop;
    private Spinner qualitySpinner;
    private TextView tvQualityFixed;
    private TextView tvStatus, tvConnectionStatus;
    private LinearLayout statsCard, nowPlayingCard, chatCard;
    private View chatHeaderRow, chatBodyContainer;
    private TextView tvChatToggle;
    private TextView tvSendRate, tvRecvRate, tvDuration;
    private TextView tvSampleRate, tvPing, tvChannels;
    private View statusDot, statusDotInner;
    // Now Playing
    private ImageView ivDuplexAlbumArt;
    private TextView tvNowPlayingTitle, tvNowPlayingSubtitle, tvNowPlayingElapsed;
    private View nowPlayingDot;
    private ImageButton btnDuplexPlayPause, btnDuplexSkipPrev, btnDuplexSkipNext;
    // Chat
    private RecyclerView rvChat;
    private EditText etChatInput;
    private ImageButton btnChatSend;
    private TextView tvChatStatus;
    private View chatStatusDot;
    private ChatAdapter duplexChatAdapter;

    private boolean isActive = false;
    private boolean scanPending = false;
    private boolean chatExpanded = true;
    private boolean userToggledChat = false;

    @Override
    public void onAttach(@NonNull Context context) {
        super.onAttach(context);
        if (context instanceof DuplexCallback) {
            callback = (DuplexCallback) context;
        }
    }

    @Nullable
    @Override
    public View onCreateView(@NonNull LayoutInflater inflater, @Nullable ViewGroup container,
                             @Nullable Bundle savedInstanceState) {
        return inflater.inflate(R.layout.fragment_duplex, container, false);
    }

    @Override
    public void onViewCreated(@NonNull View v, @Nullable Bundle savedInstanceState) {
        super.onViewCreated(v, savedInstanceState);

        scrollDuplex = v.findViewById(R.id.scrollDuplex);

        // IP Card
        ipCardContainer = v.findViewById(R.id.duplexIpCardContainer);
        tvDeviceIp = v.findViewById(R.id.tvDuplexDeviceIp);
        if (tvDeviceIp != null && getActivity() instanceof StreamFragment.StreamCallback) {
            String ip = ((StreamFragment.StreamCallback) getActivity()).getDeviceIp();
            if (ip != null && !ip.isEmpty()) {
                tvDeviceIp.setText(ip);
            }
        }

        // Connect panel
        connectPanel = v.findViewById(R.id.duplexConnectPanel);
        recentsBanner = v.findViewById(R.id.duplexRecentsBanner);

        // Buttons
        actionRow = v.findViewById(R.id.duplexActionRow);
        btnHost = v.findViewById(R.id.btnDuplexHost);
        btnJoin = v.findViewById(R.id.btnDuplexJoin);
        btnStop = v.findViewById(R.id.btnDuplexStop);
        if (btnHost != null) btnHost.setBackgroundTintList(null);
        if (btnJoin != null) btnJoin.setBackgroundTintList(null);
        if (btnStop != null) btnStop.setBackgroundTintList(null);

        if (connectPanel != null) {
            connectPanel.setRequiresPairingCode(false);
            connectPanel.setOnScanListener(() -> {
                scanPending = true;
                if (callback != null) callback.onScanForDuplexHost();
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
                                callback.onDuplexJoin(ip);
                            } else if (tvStatus != null) {
                                tvStatus.setText("Enter the host's IP address first");
                            }
                        }
                        return true;
                    }
                    return false;
                });
            }
        }

        // Quality — hide spinner, show fixed format well instead
        qualitySpinner = v.findViewById(R.id.duplexQualitySpinner);
        if (qualitySpinner != null) {
            qualitySpinner.setVisibility(View.GONE);

            ViewGroup spinnerParent = (ViewGroup) qualitySpinner.getParent();
            if (spinnerParent != null) {
                tvQualityFixed = new TextView(requireContext());
                tvQualityFixed.setText("48 kHz · Stereo · 16-bit");
                tvQualityFixed.setTextColor(ContextCompat.getColor(
                        requireContext(), R.color.ss_text_body));
                tvQualityFixed.setTextSize(13f);
                tvQualityFixed.setTypeface(ResourcesCompat.getFont(
                        requireContext(), R.font.figtree_medium));
                tvQualityFixed.setFontFeatureSettings("tnum");
                tvQualityFixed.setPadding(
                        dpToPx(14), dpToPx(10), dpToPx(14), dpToPx(10));
                tvQualityFixed.setBackgroundResource(R.drawable.ss_well_surface2);

                int spinnerIndex = spinnerParent.indexOfChild(qualitySpinner);
                if (spinnerIndex >= 0) {
                    spinnerParent.addView(tvQualityFixed, spinnerIndex + 1);
                } else {
                    spinnerParent.addView(tvQualityFixed);
                }
            }
        }

        // Status
        tvStatus = v.findViewById(R.id.duplexStatus);
        statusDot = v.findViewById(R.id.duplexStatusDot);
        statusDotInner = v.findViewById(R.id.duplexStatusDotInner);
        tvConnectionStatus = v.findViewById(R.id.tvDuplexConnectionStatus);

        // Stats
        statsCard = v.findViewById(R.id.duplexStatsCard);
        tvSendRate = v.findViewById(R.id.tvDuplexSendRate);
        tvRecvRate = v.findViewById(R.id.tvDuplexRecvRate);
        tvDuration = v.findViewById(R.id.tvDuplexDuration);
        tvSampleRate = v.findViewById(R.id.tvDuplexSampleRate);
        tvPing = v.findViewById(R.id.tvDuplexPing);
        tvChannels = v.findViewById(R.id.tvDuplexChannels);

        // Now Playing
        nowPlayingCard = v.findViewById(R.id.duplexNowPlayingCard);
        ivDuplexAlbumArt = v.findViewById(R.id.ivDuplexAlbumArt);
        tvNowPlayingTitle = v.findViewById(R.id.tvDuplexNowPlayingTitle);
        tvNowPlayingSubtitle = v.findViewById(R.id.tvDuplexNowPlayingSubtitle);
        tvNowPlayingElapsed = v.findViewById(R.id.tvDuplexNowPlayingElapsed);
        nowPlayingDot = v.findViewById(R.id.duplexNowPlayingDot);
        btnDuplexPlayPause = v.findViewById(R.id.btnDuplexPlayPause);
        btnDuplexSkipPrev = v.findViewById(R.id.btnDuplexSkipPrev);
        btnDuplexSkipNext = v.findViewById(R.id.btnDuplexSkipNext);

        if (btnDuplexPlayPause != null) {
            btnDuplexPlayPause.setOnClickListener(b -> {
                if (getContext() != null && SettingsFragment.isHapticFeedback(getContext())) {
                    b.performHapticFeedback(HapticFeedbackConstants.CONTEXT_CLICK);
                }
                animateButtonPress(btnDuplexPlayPause);
                if (callback != null) callback.onDuplexTogglePlayPause();
            });
        }
        if (btnDuplexSkipPrev != null) {
            btnDuplexSkipPrev.setOnClickListener(b -> {
                animateButtonPress(btnDuplexSkipPrev);
                if (callback != null) callback.onDuplexSkipPrev();
            });
        }
        if (btnDuplexSkipNext != null) {
            btnDuplexSkipNext.setOnClickListener(b -> {
                animateButtonPress(btnDuplexSkipNext);
                if (callback != null) callback.onDuplexSkipNext();
            });
        }

        // Chat
        chatCard = v.findViewById(R.id.duplexChatCard);
        chatHeaderRow = v.findViewById(R.id.duplexChatHeaderRow);
        chatBodyContainer = v.findViewById(R.id.duplexChatBodyContainer);
        tvChatToggle = v.findViewById(R.id.tvDuplexChatToggle);
        rvChat = v.findViewById(R.id.rvDuplexChat);
        etChatInput = v.findViewById(R.id.etDuplexChatInput);
        btnChatSend = v.findViewById(R.id.btnDuplexChatSend);
        tvChatStatus = v.findViewById(R.id.tvDuplexChatStatus);
        chatStatusDot = v.findViewById(R.id.duplexChatStatusDot);

        duplexChatAdapter = new ChatAdapter();
        rvChat.setLayoutManager(new LinearLayoutManager(requireContext()));
        rvChat.setAdapter(duplexChatAdapter);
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

        // IP card copy to clipboard with press feedback
        ipCardContainer.setOnClickListener(btn -> {
            animateButtonPress(ipCardContainer);
            String ip = tvDeviceIp.getText().toString();
            if (!ip.isEmpty() && !"Loading…".equals(ip) && !"Loading...".equals(ip)) {
                ClipboardManager cm = (ClipboardManager)
                        requireContext().getSystemService(Context.CLIPBOARD_SERVICE);
                if (cm != null) {
                    cm.setPrimaryClip(ClipData.newPlainText("IP", ip));
                    Toast.makeText(requireContext(), "IP copied", Toast.LENGTH_SHORT).show();
                }
            }
        });

        btnHost.setOnClickListener(btn -> {
            animateButtonPress(btnHost);
            if (callback != null) callback.onDuplexHost();
        });

        btnJoin.setOnClickListener(btn -> {
            animateButtonPress(btnJoin);
            String ip = getIpInput();
            if (ip.isEmpty()) {
                if (connectPanel != null) {
                    connectPanel.openManualIp();
                    connectPanel.getIpEditText().setError("Enter host IP");
                }
                tvStatus.setText("Enter the host's IP address first");
                return;
            }
            if (connectPanel != null) connectPanel.saveRecentIp(ip);
            if (callback != null) callback.onDuplexJoin(ip);
        });

        btnStop.setOnClickListener(btn -> {
            animateButtonPress(btnStop);
            if (callback != null) callback.onDuplexStop();
        });

        // Chat send
        btnChatSend.setOnClickListener(btn -> {
            animateButtonPress(btnChatSend);
            sendChatMessage();
        });
        etChatInput.setOnEditorActionListener((v2, actionId, event) -> {
            if (actionId == EditorInfo.IME_ACTION_SEND) {
                sendChatMessage();
                return true;
            }
            return false;
        });
        etChatInput.setOnFocusChangeListener((view, hasFocus) -> {
            if (hasFocus && scrollDuplex != null && chatCard != null) {
                scrollDuplex.postDelayed(() -> {
                    if (isAdded() && scrollDuplex != null && chatCard != null) {
                        scrollDuplex.smoothScrollTo(0, chatCard.getBottom());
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

    private int dpToPx(int dp) {
        return Math.round(dp * getResources().getDisplayMetrics().density);
    }

    private void sendChatMessage() {
        if (etChatInput == null) return;
        String msg = etChatInput.getText().toString().trim();
        if (msg.isEmpty()) return;
        etChatInput.setText("");
        if (callback != null) callback.onDuplexChatSend(msg);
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

    // ===== UI Update Methods (called from MainActivity) =====

    public void setDeviceIp(String ip) {
        if (tvDeviceIp != null && isAdded()) tvDeviceIp.setText(ip);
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
                    new ConnectPanelView.HostEntry("Two-way host", clean, true)));
        }
    }

    public void setActive(boolean active) {
        this.isActive = active;
        if (callback != null) callback.onDuplexActiveChanged(active);
        if (!isAdded()) return;
        if (active) {
            scanPending = false;
            userToggledChat = false;
            applyChatExpanded(true);

            if (recentsBanner != null) {
                recentsBanner.show(
                        "Keep SoundShare in Recents to preserve your active audio session.",
                        null,
                        InlineBannerView.TONE_DEEP);
            }

            if (actionRow != null) actionRow.setVisibility(View.GONE);
            btnHost.setVisibility(View.GONE);
            btnJoin.setVisibility(View.GONE);
            btnStop.setVisibility(View.VISIBLE);

            animateSlideUp(statsCard, 0);
            animateSlideUp(nowPlayingCard, 60);
            animateSlideUp(chatCard, 120);

            if (connectPanel != null) connectPanel.setEnabled(false);
        } else {
            if (recentsBanner != null) recentsBanner.hide();

            if (actionRow != null) actionRow.setVisibility(View.VISIBLE);
            btnHost.setVisibility(View.VISIBLE);
            btnJoin.setVisibility(View.VISIBLE);
            btnStop.setVisibility(View.GONE);

            animateFadeOut(statsCard);
            animateFadeOut(nowPlayingCard);
            animateFadeOut(chatCard);

            if (connectPanel != null) connectPanel.setEnabled(true);
            if (tvNowPlayingTitle != null) tvNowPlayingTitle.setText("Nothing playing");
            if (tvNowPlayingSubtitle != null) tvNowPlayingSubtitle.setText("");
            if (tvNowPlayingElapsed != null) tvNowPlayingElapsed.setText("");
            if (ivDuplexAlbumArt != null) {
                ivDuplexAlbumArt.setImageResource(R.drawable.ic_music_note);
                ivDuplexAlbumArt.setScaleType(ImageView.ScaleType.CENTER_INSIDE);
                int pad = dpToPx(16);
                ivDuplexAlbumArt.setPadding(pad, pad, pad, pad);
            }
            updateDot(statusDot, R.color.accent_orange);
            updateDot(statusDotInner, R.color.accent_orange);
        }
    }

    public void updateStatus(String msg) {
        if (!isActive && scanPending && connectPanel != null && msg != null) {
            String lower = msg.toLowerCase(Locale.US);
            if (lower.contains("no ") && lower.contains("found")) {
                scanPending = false;
                connectPanel.notifyScanFinishedEmpty();
            }
        }
        if (tvStatus != null && isAdded()) tvStatus.setText(msg);
    }

    public void updateStats(String sendRate, String recvRate, String duration) {
        if (!isAdded()) return;
        if (tvSendRate != null) tvSendRate.setText(sendRate);
        if (tvRecvRate != null) tvRecvRate.setText(recvRate);
        if (tvDuration != null) tvDuration.setText(duration);
    }

    public void updateDetailedStats(String sampleRate, String ping, String channels) {
        if (!isAdded()) return;
        if (tvSampleRate != null) tvSampleRate.setText(sampleRate);
        if (tvPing != null) tvPing.setText(ping);
        if (tvChannels != null) tvChannels.setText(channels);
    }

    public void updateConnectionStatus(String status, int colorRes) {
        if (!isAdded()) return;
        if (tvConnectionStatus != null) {
            tvConnectionStatus.setText(status);
            tvConnectionStatus.setTextColor(
                    ContextCompat.getColor(requireContext(), resolveStatusColor(colorRes)));
        }
        updateDot(statusDot, colorRes);
        updateDot(statusDotInner, colorRes);
    }

    public void updateNowPlaying(String title, String subtitle, Bitmap albumArt) {
        if (!isAdded()) return;
        if (tvNowPlayingTitle != null) tvNowPlayingTitle.setText(title);
        if (tvNowPlayingSubtitle != null) {
            tvNowPlayingSubtitle.setText(subtitle);
            tvNowPlayingSubtitle.setVisibility(
                    subtitle != null && !subtitle.isEmpty() ? View.VISIBLE : View.GONE);
        }
        if (ivDuplexAlbumArt != null) {
            if (albumArt != null) {
                ivDuplexAlbumArt.setImageBitmap(albumArt);
                ivDuplexAlbumArt.setScaleType(ImageView.ScaleType.CENTER_CROP);
                ivDuplexAlbumArt.setPadding(0, 0, 0, 0);
            } else {
                ivDuplexAlbumArt.setImageResource(R.drawable.ic_music_note);
                ivDuplexAlbumArt.setScaleType(ImageView.ScaleType.CENTER_INSIDE);
                int pad = dpToPx(16);
                ivDuplexAlbumArt.setPadding(pad, pad, pad, pad);
            }
        }
    }

    public void updateNowPlayingElapsed(String elapsed) {
        if (tvNowPlayingElapsed != null && isAdded()) tvNowPlayingElapsed.setText(elapsed);
    }

    public void setPlayPauseIcon(boolean paused) {
        if (btnDuplexPlayPause != null) {
            btnDuplexPlayPause.setImageResource(paused ? R.drawable.ic_play : R.drawable.ic_pause);
        }
    }

    public void setNowPlayingState(String statusText, int colorRes) {
        updateDot(nowPlayingDot, colorRes);
    }

    public void addChatMessage(ChatMessage msg) {
        if (duplexChatAdapter != null && isAdded()) {
            duplexChatAdapter.addMessage(msg);
            if (!chatExpanded && !userToggledChat && msg.getType() != ChatMessage.TYPE_SYSTEM) {
                applyChatExpanded(true);
            }
            rvChat.scrollToPosition(duplexChatAdapter.getItemCount() - 1);
        }
    }

    public void addSystemMessage(String text) {
        addChatMessage(new ChatMessage("", text, ChatMessage.TYPE_SYSTEM));
    }

    public void clearChat() {
        if (duplexChatAdapter != null) duplexChatAdapter.clear();
    }

    public void updateChatStatus(String status, int colorRes) {
        if (!isAdded()) return;
        if (tvChatStatus != null) {
            tvChatStatus.setText(status);
            tvChatStatus.setTextColor(
                    ContextCompat.getColor(requireContext(), resolveStatusColor(colorRes)));
        }
        updateDot(chatStatusDot, colorRes);
    }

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
