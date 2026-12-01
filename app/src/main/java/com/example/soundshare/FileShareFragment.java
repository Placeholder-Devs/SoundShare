package com.example.soundshare;

import android.content.Context;
import android.graphics.Bitmap;
import android.graphics.Typeface;
import android.os.Bundle;
import android.text.Editable;
import android.text.TextWatcher;
import android.util.Patterns;
import android.view.HapticFeedbackConstants;
import android.view.LayoutInflater;
import android.view.View;
import android.view.ViewGroup;
import android.widget.Button;
import android.widget.FrameLayout;
import android.widget.ImageButton;
import android.widget.ImageView;
import android.widget.LinearLayout;
import android.widget.ProgressBar;
import android.widget.SeekBar;
import android.widget.TextView;

import androidx.annotation.NonNull;
import androidx.annotation.Nullable;
import androidx.core.content.ContextCompat;
import androidx.core.content.res.ResourcesCompat;
import androidx.core.widget.NestedScrollView;
import androidx.fragment.app.Fragment;
import androidx.interpolator.view.animation.FastOutSlowInInterpolator;
import androidx.recyclerview.widget.ItemTouchHelper;
import androidx.recyclerview.widget.LinearLayoutManager;
import androidx.recyclerview.widget.RecyclerView;

import com.example.soundshare.ui.ConnectPanelView;
import com.example.soundshare.ui.InlineBannerView;
import com.example.soundshare.ui.PairingCodeView;

import java.util.Collections;
import java.util.List;
import java.util.Locale;

/**
 * Fragment for File Share (Party Mode): synchronized multi-phone playback, queue management,
 * file transfer, stereo channel selection, and opt-in synced lyrics.
 */
public class FileShareFragment extends Fragment implements FileQueueAdapter.OnQueueItemListener {

    public interface FileShareCallback {
        void onFileShareHost();
        void onFileShareJoin(String ip);

        default void onFileShareJoinWithCode(String ip, String code6) {
            onFileShareJoin(ip);
        }

        void onFileShareStop();
        void onScanForHost();
        void onPickAndAddSongs();
        void onSyncPlayPause();
        void onSyncSeek(int positionMs);
        void onSyncSkipNext();
        void onSyncSkipPrev();
        void onTrackSelected(int position, FileQueueItem item);
        void onTrackRemoved(int position, FileQueueItem item);
        void onTrackMoved(int fromPosition, int toPosition);
        void onTrackDownload(int position, FileQueueItem item);
        void onSaveCurrentTrack();
        void onStereoModeChanged(int mode); // 0=Both, 1=Left, 2=Right
        String getDeviceIp();
        void onCopyIp();
    }

    private FileShareCallback callback;

    // Idle state views
    private LinearLayout idleContainer;
    private LinearLayout ipCardContainer;
    private TextView tvDeviceIp;
    private Button btnHost;
    private Button btnJoin;
    private ConnectPanelView connectPanel;
    private InlineBannerView joinErrorBanner;

    // Active session views
    private LinearLayout sessionContainer;
    private View dotSessionSync;
    private TextView tvSyncPill;
    private TextView tvStatus;
    private TextView tvSessionHostIp;
    private Button btnStop;
    private LinearLayout sessionCodeContainer;
    private PairingCodeView sessionPairingCode;

    // Transfer progress card
    private LinearLayout transferCard;
    private ProgressBar transferProgressBar;
    private TextView tvTransferPercent;
    private TextView tvTransferStatus;

    // Sync playback card
    private LinearLayout playbackCard;
    private View dotNowPlayingSync;
    private TextView tvNowPlayingSyncPill;
    private FrameLayout cardAlbumArt;
    private ImageView ivPlaybackAlbumArt;
    private LinearLayout layoutPhotoLyricsOverlay;
    private TextView tvLiveLyricLine;
    private TextView tvPlaybackTitle;
    private TextView tvPlaybackArtist;
    private TextView tvPlaybackDetailsBadge;
    private TextView tvPlaybackElapsed;
    private TextView tvPlaybackDuration;
    private ImageButton btnPlayPause;
    private ImageButton btnSkipBack;
    private ImageButton btnSkipFwd;
    private SeekBar seekBarPlayback;
    private Button btnSaveCurrentTrack;

    // Lyrics section
    private Button btnToggleLyrics;
    private LinearLayout layoutLyricsContainer;
    private TextView tvLyricsSource;
    private TextView tvLyricsContent;
    private InlineBannerView lyricsOptInBanner;
    private RecyclerView rvSyncedLyrics;
    private NestedScrollView scrollLyrics;
    private SyncedLyricsAdapter syncedLyricsAdapter;
    private boolean isLyricsVisible = false;
    private LyricsHelper.ParsedLyrics currentLyrics = null;
    private int lastActiveLyricIndex = -1;
    private FileQueueItem currentTrackItem = null;

    // Queue card
    private LinearLayout queueCard;
    private TextView tvQueueHeader;
    private TextView tvQueueEmptyState;
    private Button btnAddQueueSongs;
    private RecyclerView rvPlaybackQueue;
    private FileQueueAdapter queueAdapter;
    private ItemTouchHelper itemTouchHelper;

    // Stereo mode card
    private Button btnStereoBoth;
    private Button btnStereoLeft;
    private Button btnStereoRight;
    private int currentStereoMode = 0; // 0=Both, 1=Left, 2=Right

    // State
    private boolean isActive = false;
    private boolean isHostingRole = false;
    private boolean isSeeking = false;
    private boolean scanPending = false;
    private String sessionHostIp = "";
    private String cachedPairingCode = "";

    @Override
    public void onAttach(@NonNull Context context) {
        super.onAttach(context);
        if (context instanceof FileShareCallback) {
            callback = (FileShareCallback) context;
        } else {
            throw new RuntimeException(context + " must implement FileShareCallback");
        }
    }

    @Nullable
    @Override
    public View onCreateView(@NonNull LayoutInflater inflater, @Nullable ViewGroup container,
                             @Nullable Bundle savedInstanceState) {
        View v = inflater.inflate(R.layout.fragment_file_share, container, false);

        // Idle views
        idleContainer = v.findViewById(R.id.idleContainer);
        ipCardContainer = v.findViewById(R.id.ipCardContainer);
        tvDeviceIp = v.findViewById(R.id.tvDeviceIp);
        btnHost = v.findViewById(R.id.btnHost);
        btnJoin = v.findViewById(R.id.btnJoin);
        connectPanel = v.findViewById(R.id.connectPanel);
        joinErrorBanner = v.findViewById(R.id.joinErrorBanner);

        connectPanel.setRequiresPairingCode(true);
        connectPanel.setOnScanListener(() -> {
            scanPending = true;
            if (joinErrorBanner != null) joinErrorBanner.hide();
            if (callback != null) callback.onScanForHost();
        });
        connectPanel.getIpEditText().addTextChangedListener(new TextWatcher() {
            @Override public void beforeTextChanged(CharSequence s, int start, int count, int after) {}
            @Override public void onTextChanged(CharSequence s, int start, int before, int count) {}
            @Override
            public void afterTextChanged(Editable s) {
                connectPanel.getIpEditText().setError(null);
                if (joinErrorBanner != null) joinErrorBanner.hide();
            }
        });
        connectPanel.getPairingCodeView().setOnCodeCompleteListener(code6 -> {
            connectPanel.getPairingCodeView().clearError();
            if (joinErrorBanner != null) joinErrorBanner.hide();
        });

        // Session header views
        sessionContainer = v.findViewById(R.id.sessionContainer);
        dotSessionSync = v.findViewById(R.id.dotSessionSync);
        tvSyncPill = v.findViewById(R.id.tvSyncPill);
        tvStatus = v.findViewById(R.id.status);
        tvSessionHostIp = v.findViewById(R.id.tvSessionHostIp);
        btnStop = v.findViewById(R.id.btnStop);
        sessionCodeContainer = v.findViewById(R.id.sessionCodeContainer);
        sessionPairingCode = v.findViewById(R.id.sessionPairingCode);
        sessionPairingCode.setInputMode(false);
        sessionPairingCode.setShowCopyButton(true);

        // Transfer progress
        transferCard = v.findViewById(R.id.transferCard);
        transferProgressBar = v.findViewById(R.id.transferProgressBar);
        tvTransferPercent = v.findViewById(R.id.tvTransferPercent);
        tvTransferStatus = v.findViewById(R.id.tvTransferStatus);

        // Sync playback
        playbackCard = v.findViewById(R.id.playbackCard);
        dotNowPlayingSync = v.findViewById(R.id.dotNowPlayingSync);
        tvNowPlayingSyncPill = v.findViewById(R.id.tvNowPlayingSyncPill);
        cardAlbumArt = v.findViewById(R.id.cardAlbumArt);
        if (cardAlbumArt != null) cardAlbumArt.setClipToOutline(true);
        ivPlaybackAlbumArt = v.findViewById(R.id.ivPlaybackAlbumArt);
        layoutPhotoLyricsOverlay = v.findViewById(R.id.layoutPhotoLyricsOverlay);
        tvLiveLyricLine = v.findViewById(R.id.tvLiveLyricLine);
        tvPlaybackTitle = v.findViewById(R.id.tvPlaybackTitle);
        tvPlaybackArtist = v.findViewById(R.id.tvPlaybackArtist);
        tvPlaybackDetailsBadge = v.findViewById(R.id.tvPlaybackDetailsBadge);
        tvPlaybackElapsed = v.findViewById(R.id.tvPlaybackElapsed);
        tvPlaybackDuration = v.findViewById(R.id.tvPlaybackDuration);
        btnPlayPause = v.findViewById(R.id.btnSyncPlayPause);
        btnSkipBack = v.findViewById(R.id.btnSyncSkipBack);
        btnSkipFwd = v.findViewById(R.id.btnSyncSkipFwd);
        seekBarPlayback = v.findViewById(R.id.seekBarPlayback);

        // Lyrics & Save
        btnToggleLyrics = v.findViewById(R.id.btnToggleLyrics);
        btnSaveCurrentTrack = v.findViewById(R.id.btnSaveCurrentTrack);
        layoutLyricsContainer = v.findViewById(R.id.layoutLyricsContainer);
        tvLyricsSource = v.findViewById(R.id.tvLyricsSource);
        tvLyricsContent = v.findViewById(R.id.tvLyricsContent);
        lyricsOptInBanner = v.findViewById(R.id.lyricsOptInBanner);
        rvSyncedLyrics = v.findViewById(R.id.rvSyncedLyrics);
        scrollLyrics = v.findViewById(R.id.scrollLyrics);

        syncedLyricsAdapter = new SyncedLyricsAdapter();
        rvSyncedLyrics.setLayoutManager(new LinearLayoutManager(requireContext()));
        rvSyncedLyrics.setAdapter(syncedLyricsAdapter);

        // Queue
        queueCard = v.findViewById(R.id.queueCard);
        tvQueueHeader = v.findViewById(R.id.tvQueueHeader);
        tvQueueEmptyState = v.findViewById(R.id.tvQueueEmptyState);
        btnAddQueueSongs = v.findViewById(R.id.btnAddQueueSongs);
        rvPlaybackQueue = v.findViewById(R.id.rvPlaybackQueue);

        queueAdapter = new FileQueueAdapter(this);
        rvPlaybackQueue.setLayoutManager(new LinearLayoutManager(requireContext()));
        rvPlaybackQueue.setAdapter(queueAdapter);

        ItemTouchHelper.SimpleCallback touchHelperCallback = new ItemTouchHelper.SimpleCallback(
                ItemTouchHelper.UP | ItemTouchHelper.DOWN, 0) {
            @Override
            public boolean onMove(@NonNull RecyclerView recyclerView,
                                  @NonNull RecyclerView.ViewHolder viewHolder,
                                  @NonNull RecyclerView.ViewHolder target) {
                int fromPos = viewHolder.getAdapterPosition();
                int toPos = target.getAdapterPosition();
                queueAdapter.moveItem(fromPos, toPos);
                return true;
            }

            @Override
            public void onSwiped(@NonNull RecyclerView.ViewHolder viewHolder, int direction) {
            }

            @Override
            public boolean isLongPressDragEnabled() {
                return true;
            }
        };
        itemTouchHelper = new ItemTouchHelper(touchHelperCallback);
        itemTouchHelper.attachToRecyclerView(rvPlaybackQueue);
        queueAdapter.setOnStartDragListener(viewHolder -> itemTouchHelper.startDrag(viewHolder));

        // Stereo Mode
        btnStereoBoth = v.findViewById(R.id.btnStereoBoth);
        btnStereoLeft = v.findViewById(R.id.btnStereoLeft);
        btnStereoRight = v.findViewById(R.id.btnStereoRight);
        updateStereoUI(currentStereoMode, false);

        // Initialize device IP from callback
        if (callback != null) {
            String ip = callback.getDeviceIp();
            if (ip != null && !ip.isEmpty()) {
                tvDeviceIp.setText(ip);
                sessionPairingCode.setHostIp(ip);
            }
        }

        // Click listeners
        ipCardContainer.setOnClickListener(view -> {
            view.performHapticFeedback(HapticFeedbackConstants.CONTEXT_CLICK);
            if (callback != null) callback.onCopyIp();
        });

        btnHost.setOnClickListener(view -> {
            view.performHapticFeedback(HapticFeedbackConstants.CONTEXT_CLICK);
            isHostingRole = true;
            if (callback != null) {
                sessionHostIp = callback.getDeviceIp() != null ? callback.getDeviceIp() : "";
                if (sessionPairingCode != null) {
                    sessionPairingCode.setHostIp(sessionHostIp);
                }
                callback.onFileShareHost();
            }
        });

        btnJoin.setOnClickListener(view -> handleJoinClicked(view));

        btnAddQueueSongs.setOnClickListener(view -> {
            view.performHapticFeedback(HapticFeedbackConstants.CONTEXT_CLICK);
            if (callback != null) callback.onPickAndAddSongs();
        });

        btnStop.setOnClickListener(view -> {
            view.performHapticFeedback(HapticFeedbackConstants.CONTEXT_CLICK);
            if (callback != null) callback.onFileShareStop();
        });

        btnPlayPause.setOnClickListener(view -> {
            view.performHapticFeedback(HapticFeedbackConstants.CONTEXT_CLICK);
            if (callback != null) callback.onSyncPlayPause();
        });

        btnSkipBack.setOnClickListener(view -> {
            view.performHapticFeedback(HapticFeedbackConstants.CONTEXT_CLICK);
            if (callback != null) callback.onSyncSkipPrev();
        });

        btnSkipFwd.setOnClickListener(view -> {
            view.performHapticFeedback(HapticFeedbackConstants.CONTEXT_CLICK);
            if (callback != null) callback.onSyncSkipNext();
        });

        btnSaveCurrentTrack.setOnClickListener(view -> {
            view.performHapticFeedback(HapticFeedbackConstants.CONTEXT_CLICK);
            if (callback != null) callback.onSaveCurrentTrack();
        });

        btnStereoBoth.setOnClickListener(view -> {
            view.performHapticFeedback(HapticFeedbackConstants.CLOCK_TICK);
            updateStereoUI(0, true);
        });
        btnStereoLeft.setOnClickListener(view -> {
            view.performHapticFeedback(HapticFeedbackConstants.CLOCK_TICK);
            updateStereoUI(1, true);
        });
        btnStereoRight.setOnClickListener(view -> {
            view.performHapticFeedback(HapticFeedbackConstants.CLOCK_TICK);
            updateStereoUI(2, true);
        });

        btnToggleLyrics.setOnClickListener(view -> {
            view.performHapticFeedback(HapticFeedbackConstants.CONTEXT_CLICK);
            isLyricsVisible = !isLyricsVisible;
            if (layoutLyricsContainer != null) {
                layoutLyricsContainer.setVisibility(isLyricsVisible ? View.VISIBLE : View.GONE);
            }
            btnToggleLyrics.setText(isLyricsVisible ? "Hide lyrics" : "Lyrics");
            if (isLyricsVisible && currentLyrics == null && isAdded()
                    && !SettingsFragment.isOnlineLyricsEnabled(requireContext())) {
                showLyricsOptInPrompt();
            }
        });

        seekBarPlayback.setOnSeekBarChangeListener(new SeekBar.OnSeekBarChangeListener() {
            @Override
            public void onProgressChanged(SeekBar sb, int progress, boolean fromUser) {
                if (fromUser && tvPlaybackElapsed != null) {
                    tvPlaybackElapsed.setText(formatTime(progress));
                }
            }

            @Override
            public void onStartTrackingTouch(SeekBar sb) {
                isSeeking = true;
            }

            @Override
            public void onStopTrackingTouch(SeekBar sb) {
                isSeeking = false;
                if (callback != null) {
                    callback.onSyncSeek(sb.getProgress());
                }
            }
        });

        renderPlaceholderArtwork();
        return v;
    }

    private void handleJoinClicked(View view) {
        String ip = connectPanel != null ? connectPanel.getIp() : "";
        String code = connectPanel != null ? connectPanel.getCode() : "";

        if (ip.isEmpty()) {
            if (connectPanel != null) {
                connectPanel.openManualIp();
                connectPanel.getIpEditText().setError("Enter host IP");
            }
            if (joinErrorBanner != null) {
                joinErrorBanner.show(
                        "Enter the host phone's IP address or scan Wi-Fi first.",
                        null,
                        InlineBannerView.TONE_ERROR);
            }
            return;
        }

        if (!Patterns.IP_ADDRESS.matcher(ip).matches()) {
            if (connectPanel != null) {
                connectPanel.openManualIp();
                connectPanel.getIpEditText().setError("Invalid IPv4 address");
            }
            if (joinErrorBanner != null) {
                joinErrorBanner.show(
                        "Enter a valid IPv4 address (for example 192.168.1.20).",
                        null,
                        InlineBannerView.TONE_ERROR);
            }
            return;
        }

        if (!code.isEmpty() && code.length() != 6) {
            if (connectPanel != null) {
                connectPanel.getPairingCodeView().setError("Enter all 6 digits");
            }
            if (joinErrorBanner != null) {
                joinErrorBanner.show(
                        "Enter all 6 digits of the pairing code shown on the host phone.",
                        null,
                        InlineBannerView.TONE_ERROR);
            }
            return;
        }

        if (joinErrorBanner != null) joinErrorBanner.hide();
        if (connectPanel != null) {
            connectPanel.getPairingCodeView().clearError();
            connectPanel.saveRecentIp(ip);
        }

        view.performHapticFeedback(HapticFeedbackConstants.CONTEXT_CLICK);
        isHostingRole = false;
        sessionHostIp = ip;

        if (callback != null) {
            if (code.length() == 6) {
                callback.onFileShareJoinWithCode(ip, code);
            } else {
                callback.onFileShareJoin(ip);
            }
        }
    }

    private void updateStereoUI(int mode, boolean notifyCallback) {
        currentStereoMode = mode;
        if (btnStereoBoth == null || btnStereoLeft == null || btnStereoRight == null || !isAdded()) {
            return;
        }

        Button[] buttons = {btnStereoBoth, btnStereoLeft, btnStereoRight};
        String[] labels = {"Both", "Left", "Right"};
        Typeface semi = ResourcesCompat.getFont(requireContext(), R.font.figtree_semibold);
        Typeface med = ResourcesCompat.getFont(requireContext(), R.font.figtree_medium);

        for (int i = 0; i < buttons.length; i++) {
            boolean selected = (i == mode);
            buttons[i].setSelected(selected);
            Typeface tf = selected ? semi : med;
            if (tf != null) buttons[i].setTypeface(tf);
            buttons[i].setContentDescription(labels[i] + (selected ? ", selected" : ", not selected"));
        }

        if (notifyCallback && callback != null) {
            callback.onStereoModeChanged(mode);
        }
    }

    // ===== QUEUE ADAPTER CALLBACKS =====

    @Override
    public void onTrackSelected(int position, FileQueueItem item) {
        if (callback != null) callback.onTrackSelected(position, item);
    }

    @Override
    public void onTrackRemoved(int position, FileQueueItem item) {
        if (callback != null) callback.onTrackRemoved(position, item);
    }

    @Override
    public void onTrackMoved(int fromPosition, int toPosition) {
        if (callback != null) callback.onTrackMoved(fromPosition, toPosition);
    }

    @Override
    public void onTrackDownload(int position, FileQueueItem item) {
        if (callback != null) callback.onTrackDownload(position, item);
    }

    // ===== PUBLIC METHODS — called by MainActivity & FileShareController =====

    public void setDeviceIp(String ip) {
        String clean = (ip == null || ip.trim().isEmpty()) ? "Loading…" : ip.trim();
        if (tvDeviceIp != null) tvDeviceIp.setText(clean);
        if (isHostingRole && !clean.equals("Loading…")) {
            sessionHostIp = clean;
            if (tvSessionHostIp != null) {
                tvSessionHostIp.setText("Host IP: " + clean);
            }
            if (sessionPairingCode != null) {
                sessionPairingCode.setHostIp(clean);
            }
        }
    }

    public void setPairingCode(@Nullable String code) {
        cachedPairingCode = code == null ? "" : code.trim();
        if (sessionPairingCode != null) {
            sessionPairingCode.setHostIp(sessionHostIp);
            sessionPairingCode.setCode(cachedPairingCode);
        }
        if (sessionCodeContainer != null) {
            sessionCodeContainer.setVisibility(
                    isHostingRole && !cachedPairingCode.isEmpty() ? View.VISIBLE : View.GONE);
        }
    }

    public void setSessionInfo(boolean isHost, @Nullable String hostIp) {
        this.isHostingRole = isHost;
        if (hostIp != null && !hostIp.trim().isEmpty()) {
            this.sessionHostIp = hostIp.trim();
        }
        if (btnStop != null) {
            btnStop.setText(isHost ? "Stop" : "Leave");
        }
        if (tvSessionHostIp != null) {
            String shown = sessionHostIp.isEmpty() ? "--" : sessionHostIp;
            tvSessionHostIp.setText("Host IP: " + shown);
        }
        if (sessionPairingCode != null) {
            sessionPairingCode.setHostIp(sessionHostIp);
        }
        if (sessionCodeContainer != null) {
            sessionCodeContainer.setVisibility(
                    isHost && !cachedPairingCode.isEmpty() ? View.VISIBLE : View.GONE);
        }
    }

    public void setSyncStatus(boolean synced, int peerCount, boolean isHost) {
        this.isHostingRole = isHost;
        if (btnStop != null) {
            btnStop.setText(isHost ? "Stop" : "Leave");
        }
        String pillText;
        boolean sessionSyncedDot = false;
        if (isHost) {
            if (peerCount <= 0) {
                pillText = "Party sync · Hosting";
            } else if (synced) {
                pillText = peerCount == 1 ? "Party sync · 1 phone" : "Party sync · " + peerCount + " phones";
                sessionSyncedDot = true;
            } else {
                pillText = "Party sync · Syncing";
            }
        } else {
            if (synced) {
                pillText = peerCount > 1 ? "Party sync · " + peerCount + " phones" : "Party sync · Synced";
                sessionSyncedDot = true;
            } else {
                pillText = "Party sync · Syncing";
            }
        }
        if (dotSessionSync != null) {
            dotSessionSync.setVisibility(sessionSyncedDot ? View.VISIBLE : View.GONE);
        }
        if (tvSyncPill != null) {
            tvSyncPill.setText(pillText);
            if (isAdded()) {
                tvSyncPill.setTextColor(ContextCompat.getColor(requireContext(),
                        sessionSyncedDot ? R.color.ss_accent_teal_text : R.color.ss_text_body));
            }
        }
        boolean nowPlayingSynced = isHost ? (peerCount <= 0 || synced) : synced;
        if (dotNowPlayingSync != null) {
            dotNowPlayingSync.setVisibility(nowPlayingSynced ? View.VISIBLE : View.GONE);
        }
        if (tvNowPlayingSyncPill != null) {
            tvNowPlayingSyncPill.setText(nowPlayingSynced ? "Synced" : "Syncing clock…");
            if (isAdded()) {
                tvNowPlayingSyncPill.setTextColor(ContextCompat.getColor(requireContext(),
                        nowPlayingSynced ? R.color.ss_accent_teal_text : R.color.ss_text_body));
            }
        }
    }

    public void setStatus(String status) {
        if (status != null && !isActive && connectPanel != null
                && status.toLowerCase(Locale.US).contains("no host found")) {
            scanPending = false;
            connectPanel.notifyScanFinishedEmpty();
        }
        if (tvStatus != null && status != null) {
            tvStatus.setText(status);
        }
    }

    public void setPeerIp(String ip) {
        if (connectPanel != null) {
            connectPanel.setIp(ip);
            if (scanPending && ip != null && !ip.trim().isEmpty()) {
                scanPending = false;
                connectPanel.showDiscoveredHosts(Collections.singletonList(
                        new ConnectPanelView.HostEntry("File Share host", ip.trim(), true)));
            }
        }
        if (!isHostingRole && ip != null && !ip.trim().isEmpty()) {
            sessionHostIp = ip.trim();
            if (tvSessionHostIp != null) {
                tvSessionHostIp.setText("Host IP: " + sessionHostIp);
            }
        }
    }

    public void showScanResult(@Nullable String hostIp) {
        scanPending = false;
        if (connectPanel == null) return;
        if (hostIp == null || hostIp.trim().isEmpty()) {
            connectPanel.notifyScanFinishedEmpty();
        } else {
            String clean = hostIp.trim();
            connectPanel.setIp(clean);
            connectPanel.showDiscoveredHosts(Collections.singletonList(
                    new ConnectPanelView.HostEntry("File Share host", clean, true)));
        }
    }

    public void updateQueue(List<FileQueueItem> items, int currentPlayingIndex) {
        if (queueAdapter == null) return;
        queueAdapter.setItems(items);
        queueAdapter.setCurrentPlayingIndex(currentPlayingIndex);

        int count = items != null ? items.size() : 0;
        if (tvQueueHeader != null) {
            if (count == 0) {
                tvQueueHeader.setText("Queue");
            } else if (count == 1) {
                tvQueueHeader.setText("Queue · 1 song");
            } else {
                tvQueueHeader.setText("Queue · " + count + " songs");
            }
        }
        if (tvQueueEmptyState != null) {
            tvQueueEmptyState.setVisibility(count == 0 ? View.VISIBLE : View.GONE);
        }
        if (rvPlaybackQueue != null) {
            rvPlaybackQueue.setVisibility(count > 0 ? View.VISIBLE : View.GONE);
        }
    }

    public void moveQueueItemLocally(int fromPosition, int toPosition) {
        if (queueAdapter != null) {
            queueAdapter.moveItem(fromPosition, toPosition);
        }
    }

    public void showConnectedUI() {
        isActive = true;
        scanPending = false;
        if (idleContainer != null) idleContainer.setVisibility(View.GONE);
        if (sessionContainer != null) {
            sessionContainer.animate().cancel();
            sessionContainer.setVisibility(View.VISIBLE);
            sessionContainer.setAlpha(0f);
            sessionContainer.animate()
                    .alpha(1f)
                    .setDuration(180)
                    .setInterpolator(new FastOutSlowInInterpolator())
                    .start();
        }
        if (connectPanel != null) connectPanel.setEnabled(false);

        if (btnStop != null) {
            btnStop.setText(isHostingRole ? "Stop" : "Leave");
        }
        if (tvSessionHostIp != null) {
            String ip = sessionHostIp;
            if (ip.isEmpty() && isHostingRole && callback != null && callback.getDeviceIp() != null) {
                ip = callback.getDeviceIp();
            }
            tvSessionHostIp.setText("Host IP: " + (ip.isEmpty() ? "--" : ip));
            if (sessionPairingCode != null) {
                sessionPairingCode.setHostIp(ip);
            }
        }
        if (dotSessionSync != null) dotSessionSync.setVisibility(View.GONE);
        if (tvSyncPill != null) {
            tvSyncPill.setText(isHostingRole ? "Party sync · Hosting" : "Party sync · Syncing");
            if (isAdded()) {
                tvSyncPill.setTextColor(ContextCompat.getColor(requireContext(), R.color.ss_text_body));
            }
        }
        if (dotNowPlayingSync != null) dotNowPlayingSync.setVisibility(View.GONE);
        if (tvNowPlayingSyncPill != null) {
            tvNowPlayingSyncPill.setText("Syncing clock…");
            if (isAdded()) {
                tvNowPlayingSyncPill.setTextColor(ContextCompat.getColor(requireContext(), R.color.ss_text_body));
            }
        }
        if (sessionCodeContainer != null) {
            sessionCodeContainer.setVisibility(
                    isHostingRole && !cachedPairingCode.isEmpty() ? View.VISIBLE : View.GONE);
        }
    }

    public void showTransferProgress(boolean show) {
        if (transferCard == null) return;
        transferCard.animate().cancel();
        transferCard.setTranslationY(0f);
        if (show) {
            if (tvTransferStatus != null) tvTransferStatus.setText("Copying songs…");
            if (tvTransferPercent != null) tvTransferPercent.setText("0%");
            if (transferProgressBar != null) transferProgressBar.setProgress(0);
            if (transferCard.getVisibility() != View.VISIBLE) {
                transferCard.setAlpha(0f);
                transferCard.setVisibility(View.VISIBLE);
                transferCard.animate()
                        .alpha(1f)
                        .setDuration(180)
                        .setInterpolator(new FastOutSlowInInterpolator())
                        .start();
            } else {
                transferCard.setAlpha(1f);
            }
        } else {
            if (transferCard.getVisibility() == View.VISIBLE) {
                transferCard.animate()
                        .alpha(0f)
                        .setDuration(180)
                        .setInterpolator(new FastOutSlowInInterpolator())
                        .withEndAction(() -> {
                            if (transferCard != null) transferCard.setVisibility(View.GONE);
                        })
                        .start();
            }
        }
    }

    public void updateTransferProgress(int percent, String speed) {
        if (transferProgressBar == null) return;
        int clamped = Math.max(0, Math.min(100, percent));
        transferProgressBar.setProgress(clamped);
        if (tvTransferPercent != null) tvTransferPercent.setText(clamped + "%");
        if (tvTransferStatus != null) {
            tvTransferStatus.setText(speed != null && !speed.isEmpty() ? speed : "Copying songs…");
        }
    }

    public void setTransferComplete() {
        if (tvTransferStatus != null) tvTransferStatus.setText("Transfer complete");
        if (transferProgressBar != null) transferProgressBar.setProgress(100);
        if (tvTransferPercent != null) tvTransferPercent.setText("100%");
    }

    public void showPlaybackControls(boolean show) {
        if (playbackCard == null) return;
        playbackCard.animate().cancel();
        playbackCard.setTranslationY(0f);
        if (show) {
            if (playbackCard.getVisibility() != View.VISIBLE) {
                playbackCard.setAlpha(0f);
                playbackCard.setVisibility(View.VISIBLE);
                playbackCard.animate()
                        .alpha(1f)
                        .setDuration(180)
                        .setInterpolator(new FastOutSlowInInterpolator())
                        .start();
            } else {
                playbackCard.setAlpha(1f);
            }
        } else {
            playbackCard.setVisibility(View.GONE);
        }
    }

    public void updatePlayback(int positionMs, int durationMs, boolean isPlaying) {
        if (seekBarPlayback == null) return;
        seekBarPlayback.setMax(durationMs);
        if (!isSeeking) {
            seekBarPlayback.setProgress(positionMs);
            if (tvPlaybackElapsed != null) tvPlaybackElapsed.setText(formatTime(positionMs));
        }
        if (tvPlaybackDuration != null) tvPlaybackDuration.setText(formatTime(durationMs));
        setPlayPauseIcon(isPlaying);

        if (currentLyrics != null && currentLyrics.isSynced) {
            int activeIdx = currentLyrics.getActiveLineIndex(positionMs);
            if (activeIdx != lastActiveLyricIndex) {
                lastActiveLyricIndex = activeIdx;
                String activeText = currentLyrics.getActiveLineText(positionMs);

                if (tvLiveLyricLine != null) {
                    if (activeText != null && !activeText.trim().isEmpty()) {
                        tvLiveLyricLine.setText(activeText);
                        if (layoutPhotoLyricsOverlay != null
                                && layoutPhotoLyricsOverlay.getVisibility() != View.VISIBLE) {
                            layoutPhotoLyricsOverlay.setVisibility(View.VISIBLE);
                            layoutPhotoLyricsOverlay.setAlpha(0f);
                            layoutPhotoLyricsOverlay.animate()
                                    .alpha(1f)
                                    .setDuration(180)
                                    .setInterpolator(new FastOutSlowInInterpolator())
                                    .start();
                        }
                    } else if (layoutPhotoLyricsOverlay != null) {
                        layoutPhotoLyricsOverlay.setVisibility(View.GONE);
                    }
                }

                if (syncedLyricsAdapter != null && rvSyncedLyrics != null) {
                    syncedLyricsAdapter.updateActiveIndex(activeIdx, rvSyncedLyrics);
                }
            }
        }
    }

    public void setCurrentTrackItem(@Nullable FileQueueItem item) {
        this.currentTrackItem = item;
    }

    public void setCurrentPlayingTrack(int index, String fileName, String artist, String album,
                                       String formatDesc, Bitmap albumArt, int durationMs) {
        if (tvPlaybackTitle != null) tvPlaybackTitle.setText(fileName);
        if (tvPlaybackArtist != null) {
            String artText = (artist != null && !artist.isEmpty() && !"Unknown Artist".equals(artist))
                    ? artist + (album != null && !album.isEmpty() ? " · " + album : "")
                    : (album != null && !album.isEmpty() ? album : "Synced playback");
            tvPlaybackArtist.setText(artText);
        }
        if (tvPlaybackDetailsBadge != null) {
            String badge = (formatDesc != null && !formatDesc.trim().isEmpty()) ? formatDesc.trim() : "Lossless";
            tvPlaybackDetailsBadge.setText(badge);
            String lower = badge.toLowerCase(Locale.US);
            boolean isLossless = lower.contains("lossless") || lower.contains("flac");
            if (isAdded()) {
                tvPlaybackDetailsBadge.setBackgroundResource(
                        isLossless ? R.drawable.ss_well_brass : R.drawable.ss_well_deep);
                tvPlaybackDetailsBadge.setTextColor(ContextCompat.getColor(requireContext(),
                        isLossless ? R.color.ss_accent_brass_deep_ink : R.color.ss_text_body));
            }
        }
        if (ivPlaybackAlbumArt != null) {
            if (albumArt != null) {
                ivPlaybackAlbumArt.clearColorFilter();
                ivPlaybackAlbumArt.setImageBitmap(albumArt);
                ivPlaybackAlbumArt.setScaleType(ImageView.ScaleType.CENTER_CROP);
                ivPlaybackAlbumArt.setPadding(0, 0, 0, 0);
            } else {
                renderPlaceholderArtwork();
            }
        }
        if (queueAdapter != null) queueAdapter.setCurrentPlayingIndex(index);
        if (seekBarPlayback != null) {
            seekBarPlayback.setMax(durationMs);
            seekBarPlayback.setProgress(0);
        }
        if (tvPlaybackElapsed != null) tvPlaybackElapsed.setText("0:00");
        if (tvPlaybackDuration != null) tvPlaybackDuration.setText(formatTime(durationMs));

        if (tvLiveLyricLine != null) tvLiveLyricLine.setText("");
        if (layoutPhotoLyricsOverlay != null) layoutPhotoLyricsOverlay.setVisibility(View.GONE);
    }

    public void setCurrentPlayingTrack(int index, String fileName, int durationMs) {
        setCurrentPlayingTrack(index, fileName, "Unknown Artist", "", "Lossless", null, durationMs);
    }

    public void setPlaybackTitle(String title) {
        if (tvPlaybackTitle != null) tvPlaybackTitle.setText(title);
    }

    public void setPlayPauseIcon(boolean isPlaying) {
        if (btnPlayPause != null) {
            btnPlayPause.setImageResource(isPlaying ? R.drawable.ic_pause : R.drawable.ic_play);
            btnPlayPause.setContentDescription(isPlaying ? "Pause" : "Play");
        }
    }

    public void setLyrics(LyricsHelper.ParsedLyrics lyrics) {
        currentLyrics = lyrics;
        lastActiveLyricIndex = -1;
        if (lyricsOptInBanner != null) lyricsOptInBanner.hide();

        if (lyrics == null) {
            if (tvLyricsSource != null) tvLyricsSource.setText("");
            if (tvLyricsContent != null) tvLyricsContent.setText("No lyrics available");
            if (rvSyncedLyrics != null) rvSyncedLyrics.setVisibility(View.GONE);
            if (scrollLyrics != null) scrollLyrics.setVisibility(View.VISIBLE);
            if (layoutPhotoLyricsOverlay != null) layoutPhotoLyricsOverlay.setVisibility(View.GONE);
            return;
        }

        if (tvLyricsSource != null) {
            tvLyricsSource.setText(lyrics.source != null ? lyrics.source : "");
        }

        if (lyrics.isSynced && !lyrics.lines.isEmpty()) {
            if (rvSyncedLyrics != null) {
                rvSyncedLyrics.setVisibility(View.VISIBLE);
                syncedLyricsAdapter.setLines(lyrics.lines);
            }
            if (scrollLyrics != null) scrollLyrics.setVisibility(View.GONE);
        } else {
            if (rvSyncedLyrics != null) rvSyncedLyrics.setVisibility(View.GONE);
            if (scrollLyrics != null) scrollLyrics.setVisibility(View.VISIBLE);
            if (tvLyricsContent != null) {
                tvLyricsContent.setText(!lyrics.plainText.isEmpty() ? lyrics.plainText : "No lyrics available");
            }
            if (layoutPhotoLyricsOverlay != null) layoutPhotoLyricsOverlay.setVisibility(View.GONE);
        }
    }

    public void setLyricsLoading() {
        currentLyrics = null;
        lastActiveLyricIndex = -1;
        if (lyricsOptInBanner != null) lyricsOptInBanner.hide();
        boolean onlineEnabled = isAdded() && SettingsFragment.isOnlineLyricsEnabled(requireContext());
        if (tvLyricsSource != null) tvLyricsSource.setText(onlineEnabled ? "Fetching…" : "Local");
        if (tvLyricsContent != null) {
            tvLyricsContent.setText(onlineEnabled ? "Searching for lyrics…" : "Checking local lyrics…");
        }
        if (rvSyncedLyrics != null) rvSyncedLyrics.setVisibility(View.GONE);
        if (scrollLyrics != null) scrollLyrics.setVisibility(View.VISIBLE);
        if (layoutPhotoLyricsOverlay != null) layoutPhotoLyricsOverlay.setVisibility(View.GONE);
        if (tvLiveLyricLine != null) tvLiveLyricLine.setText("");
    }

    public void showLyricsOptInPrompt() {
        currentLyrics = null;
        lastActiveLyricIndex = -1;
        if (tvLyricsSource != null) tvLyricsSource.setText("Off");
        if (rvSyncedLyrics != null) rvSyncedLyrics.setVisibility(View.GONE);
        if (scrollLyrics != null) scrollLyrics.setVisibility(View.GONE);
        if (layoutPhotoLyricsOverlay != null) layoutPhotoLyricsOverlay.setVisibility(View.GONE);
        if (tvLiveLyricLine != null) tvLiveLyricLine.setText("");

        if (lyricsOptInBanner != null) {
            lyricsOptInBanner.show(
                    "Online lyrics are off.",
                    "Enable lookup to fetch synced lyrics from lrclib.net and api.lyrics.ovh.",
                    InlineBannerView.TONE_DEEP,
                    "Enable lookup",
                    v -> {
                        if (!isAdded()) return;
                        v.performHapticFeedback(HapticFeedbackConstants.CONTEXT_CLICK);
                        SettingsFragment.setOnlineLyricsEnabled(requireContext(), true);
                        retryLyricsFetch();
                    },
                    false);
        }
    }

    private void retryLyricsFetch() {
        if (!isAdded() || currentTrackItem == null) return;
        final FileQueueItem item = currentTrackItem;
        final String requestedId = item.getId();
        setLyricsLoading();
        LyricsHelper.fetchLyrics(requireContext().getApplicationContext(), item, new LyricsHelper.LyricsCallback() {
            @Override
            public void onLyricsLoaded(LyricsHelper.ParsedLyrics lyrics) {
                if (!isAdded() || currentTrackItem == null || !requestedId.equals(currentTrackItem.getId())) return;
                setLyrics(lyrics);
            }

            @Override
            public void onLyricsError(String message) {
                if (!isAdded() || currentTrackItem == null || !requestedId.equals(currentTrackItem.getId())) return;
                if (LyricsHelper.ERROR_ONLINE_LYRICS_DISABLED.equals(message)) {
                    showLyricsOptInPrompt();
                } else {
                    setLyrics(null);
                }
            }
        });
    }

    public void resetUI() {
        isActive = false;
        isHostingRole = false;
        scanPending = false;
        sessionHostIp = "";
        cachedPairingCode = "";
        currentTrackItem = null;

        if (idleContainer != null) idleContainer.setVisibility(View.VISIBLE);
        if (sessionContainer != null) sessionContainer.setVisibility(View.GONE);
        if (connectPanel != null) {
            connectPanel.setEnabled(true);
            connectPanel.getPairingCodeView().clearError();
        }
        if (joinErrorBanner != null) joinErrorBanner.hide();
        if (sessionPairingCode != null) {
            sessionPairingCode.setHostIp("");
            sessionPairingCode.setCode("");
        }
        if (sessionCodeContainer != null) sessionCodeContainer.setVisibility(View.GONE);

        showTransferProgress(false);
        showPlaybackControls(false);

        currentLyrics = null;
        lastActiveLyricIndex = -1;
        isLyricsVisible = false;
        if (layoutLyricsContainer != null) layoutLyricsContainer.setVisibility(View.GONE);
        if (lyricsOptInBanner != null) lyricsOptInBanner.hide();
        if (btnToggleLyrics != null) btnToggleLyrics.setText("Lyrics");
        if (tvLyricsContent != null) tvLyricsContent.setText("Loading lyrics…");
        if (rvSyncedLyrics != null) rvSyncedLyrics.setVisibility(View.GONE);
        if (scrollLyrics != null) scrollLyrics.setVisibility(View.VISIBLE);
        if (layoutPhotoLyricsOverlay != null) layoutPhotoLyricsOverlay.setVisibility(View.GONE);
        if (tvLiveLyricLine != null) tvLiveLyricLine.setText("");

        renderPlaceholderArtwork();
        if (tvPlaybackTitle != null) tvPlaybackTitle.setText("--");
        if (tvPlaybackArtist != null) tvPlaybackArtist.setText("Unknown artist");
        if (tvPlaybackDetailsBadge != null) {
            tvPlaybackDetailsBadge.setText("Lossless");
            tvPlaybackDetailsBadge.setBackgroundResource(R.drawable.ss_well_deep);
            if (isAdded()) {
                tvPlaybackDetailsBadge.setTextColor(ContextCompat.getColor(requireContext(), R.color.ss_text_body));
            }
        }
        if (tvStatus != null) tvStatus.setText("Idle");
        if (dotSessionSync != null) dotSessionSync.setVisibility(View.GONE);
        if (tvSyncPill != null) {
            tvSyncPill.setText("Party sync");
            if (isAdded()) {
                tvSyncPill.setTextColor(ContextCompat.getColor(requireContext(), R.color.ss_text_body));
            }
        }
        if (dotNowPlayingSync != null) dotNowPlayingSync.setVisibility(View.GONE);
        if (tvNowPlayingSyncPill != null) {
            tvNowPlayingSyncPill.setText("Syncing clock…");
            if (isAdded()) {
                tvNowPlayingSyncPill.setTextColor(ContextCompat.getColor(requireContext(), R.color.ss_text_body));
            }
        }
        if (tvSessionHostIp != null) tvSessionHostIp.setText("Host IP: --");
        updateQueue(null, -1);
    }

    public String getPeerIp() {
        return connectPanel != null ? connectPanel.getIp() : "";
    }

    private void renderPlaceholderArtwork() {
        if (ivPlaybackAlbumArt == null || !isAdded()) return;
        int pad = Math.round(48 * getResources().getDisplayMetrics().density);
        ivPlaybackAlbumArt.setImageResource(R.drawable.ic_music_note);
        ivPlaybackAlbumArt.setColorFilter(ContextCompat.getColor(requireContext(), R.color.ss_text_body));
        ivPlaybackAlbumArt.setScaleType(ImageView.ScaleType.CENTER_INSIDE);
        ivPlaybackAlbumArt.setPadding(pad, pad, pad, pad);
    }

    private String formatTime(int ms) {
        int totalSec = Math.max(0, ms) / 1000;
        int min = totalSec / 60;
        int sec = totalSec % 60;
        return String.format(Locale.US, "%d:%02d", min, sec);
    }
}
