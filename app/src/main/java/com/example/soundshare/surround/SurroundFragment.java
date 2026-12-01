package com.example.soundshare.surround;

import android.Manifest;
import android.content.ComponentName;
import android.content.Context;
import android.content.Intent;
import android.content.ServiceConnection;
import android.content.pm.PackageManager;
import android.content.res.ColorStateList;
import android.graphics.Color;
import android.graphics.Typeface;
import android.graphics.drawable.GradientDrawable;
import android.net.ConnectivityManager;
import android.net.LinkAddress;
import android.net.LinkProperties;
import android.net.Network;
import android.net.NetworkCapabilities;
import android.net.Uri;
import android.os.Build;
import android.os.Bundle;
import android.os.Handler;
import android.os.IBinder;
import android.os.Looper;
import android.os.SystemClock;
import android.provider.Settings;
import android.view.HapticFeedbackConstants;
import android.view.LayoutInflater;
import android.view.View;
import android.view.ViewGroup;
import android.widget.ArrayAdapter;
import android.widget.Button;
import android.widget.CheckBox;
import android.widget.EditText;
import android.widget.LinearLayout;
import android.widget.ProgressBar;
import android.widget.RadioButton;
import android.widget.Spinner;
import android.widget.TextView;

import androidx.activity.result.ActivityResultLauncher;
import androidx.activity.result.contract.ActivityResultContracts;
import androidx.annotation.NonNull;
import androidx.annotation.Nullable;
import androidx.core.content.ContextCompat;
import androidx.core.content.res.ResourcesCompat;
import androidx.core.graphics.Insets;
import androidx.core.view.ViewCompat;
import androidx.core.view.WindowInsetsCompat;
import androidx.fragment.app.Fragment;

import com.example.soundshare.R;
import com.example.soundshare.ui.ConnectPanelView;
import com.example.soundshare.ui.InlineBannerView;
import com.example.soundshare.ui.PairingCodeView;
import com.google.android.material.bottomsheet.BottomSheetDialog;

import java.net.Inet4Address;
import java.net.InetAddress;
import java.net.NetworkInterface;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Locale;

/**
 * 5.1 Surround screen (plan.md Phase 2 &amp; Phase 3, uiux_skill.md §6–7):
 * strict Idle -&gt; Pairing -&gt; Active state machine, unified ConnectPanelView + 3+3 PairingCodeView,
 * RoomMapView with 4 accessible node states, and Host speaker-management BottomSheetDialog.
 *
 * <p>Hosted directly inside {@code MainActivity}'s 4-tab bar and also embedded by
 * {@link SurroundActivity} when launched from the foreground-service notification.
 * The session lives in {@link SurroundService}; this fragment binds to it with flag 0,
 * preserving {@code pendingPick} across the document picker and renewing dead bindings in
 * {@code onBindingDied}.
 */
public class SurroundFragment extends Fragment implements SurroundService.Listener {

    private static final long TELEMETRY_PERIOD_MS = 500;
    private static final int DISCOVERY_TIMEOUT_MS = 3500;
    private static final int[] HOST_MODES = {
            SurroundProtocol.MODE_PCM16, SurroundProtocol.MODE_PCM24,
            SurroundProtocol.MODE_FLAC16, SurroundProtocol.MODE_FLAC24};

    private static final String[] EXCLUDED_IFACE_PREFIXES = {
            "rmnet", "ccmni", "tun", "ppp", "v4-", "clat", "dummy", "ipsec", "r_rmnet", "ifb",
            "seth_", "sipa_"
    };
    private static final String[] PREFERRED_IFACE_PREFIXES = {
            "wlan", "ap", "swlan", "softap", "eth", "rndis", "usb", "bt-pan"
    };

    private final Handler main = new Handler(Looper.getMainLooper());
    private final long[] telemetry = new long[SurroundProtocol.TELEMETRY_SLOTS];

    private SurroundService service;
    private boolean bound;
    private SurroundDeviceCache cache;
    private String deviceKey;
    private boolean available;

    // Header & Idle
    private TextView livePill, modePeerDesc, modeHostDesc, idleAdvancedToggle;
    private InlineBannerView unavailableBanner, idleErrorBanner;
    private View idleCard, idleHostOptions, idleHostAdvanced;
    private RadioButton modePeer, modeHost;
    private View startStopBtn;
    private ProgressBar startStopProgress;
    private TextView startStopLabel;
    private EditText hostName;
    private Spinner hostModeSpinner;
    private CheckBox bassMgmt, virtual51;

    // Host Active
    private View hostSection, pairingBlock, hostVirtual51Row;
    private TextView hostStatus, hostMessage, hostStopLabel, hostIpView;
    private View hostStopBtn;
    private ProgressBar hostStopProgress;
    private PairingCodeView pairingCode;
    private Button rotateCode, pickFile, hostCalibrateBtn;
    private InlineBannerView hostLocalAudioBanner, hostFaultBanner, sourceErrorBanner,
            hostHintBanner, hostDeliveryBanner, hostCalBanner;
    private TextView formatBadge, trackNameView, trackElapsedView, hostStreamInfo,
            hostVirtual51Pill, noSpeakersHint, rosterTitle, hostCalResults,
            hostAdvancedToggle, hostTelemetry;
    private RoomMapView hostMap;
    private LinearLayout rosterList;
    private View hostAdvanced;

    // Speaker Active
    private View peerSection, peerActiveCard, peerTuningCard;
    private TextView peerStatus, peerMessage, peerStopLabel, connectCardTitle, connectedSummary,
            roleText, nudgeValue, peerAdvancedToggle, peerTelemetry;
    private View peerStopBtn;
    private ProgressBar peerStopProgress;
    private InlineBannerView peerErrorBanner, connectErrorBanner, peerDiagnosisBanner,
            peerSilentBanner, calBanner, nudgeErrorBanner;
    private ConnectPanelView connectPanel;
    private Button connectBtn, anyRole, calibrateBtn, nudgeMinus, nudgePlus, latencySave;
    private RoomMapView peerMap;
    private EditText latencyMs;
    private View peerAdvanced;

    private TextView bitperfectNote;

    private SurroundMicCalibrator mic;
    private ActivityResultLauncher<String> micPermission;
    private ActivityResultLauncher<String[]> pickAudio;

    private int capturingCalId = 0;
    private long capturingStartNs = 0;
    private int capturingDurationMs = 0;

    private boolean idleAdvancedOpen;
    private boolean advancedOpen;
    private boolean pendingRestartHost;
    private boolean pendingRestartVirtual51 = true;
    private int lastPeerState = SurroundProtocol.STATE_IDLE;
    private long hostStreamStartedAtMs = 0;
    private long peerStreamStartedAtMs = 0;
    private long peerSilentDismissedKey = -1;
    private BottomSheetDialog speakerSheet;
    private boolean ticking;

    /**
     * A file picked while the service was unbound. The picker stops the host activity (onStop
     * unbinds), and its result is delivered right after onStart, before the asynchronous rebind
     * has connected, so the pick is kept here and handled in onServiceConnected.
     */
    private Uri pendingPick;

    /** True between onStart and onStop (the only time a binding should exist). */
    private boolean started;

    public SurroundFragment() {
    }

    private final ServiceConnection conn = new ServiceConnection() {
        @Override
        public void onServiceConnected(ComponentName name, IBinder b) {
            service = ((SurroundService.LocalBinder) b).service();
            service.addListener(SurroundFragment.this);
            Uri pick = pendingPick;
            pendingPick = null;
            if (pick != null) onFilePicked(pick);
            refresh();
        }

        @Override
        public void onServiceDisconnected(ComponentName name) {
            if (service != null) service.removeListener(SurroundFragment.this);
            service = null;
            refresh();
        }

        /**
         * The flag-0 binding does not keep the service alive, so a completed Stop destroys it and
         * Android declares this binding dead: it will never connect to the next service
         * instance. Without a rebind the screen kept the destroyed instance, showed a stale
         * "Starting…" after the next Start, and Stop acted on the dead instance (device bug,
         * 2026-11-29). Drop it and bind again; the new binding connects once a session
         * starts the service.
         */
        @Override
        public void onBindingDied(ComponentName name) {
            if (service != null) service.removeListener(SurroundFragment.this);
            service = null;
            if (bound) {
                Context ctx = getContext();
                if (ctx != null) {
                    try {
                        ctx.unbindService(this);
                    } catch (IllegalArgumentException ignored) {
                    }
                }
                bound = false;
                main.post(() -> {
                    Context c = getContext();
                    if (started && !bound && c != null) {
                        bound = c.bindService(new Intent(c, SurroundService.class), conn, 0);
                    }
                    refresh();
                });
            }
            refresh();
        }
    };

    private final Runnable telemetryTick = new Runnable() {
        @Override
        public void run() {
            if (!ticking || !isAdded() || getView() == null) return;
            SurroundService s = service;
            if (s != null && s.hasEngine()) {
                boolean hasTel = s.getTelemetry(telemetry) == SurroundProtocol.OK;
                if (s.mode() == SurroundService.MODE_HOST) {
                    renderHostTrackAndDelivery(s, hasTel);
                    if (hasTel) {
                        hostTelemetry.setText(SurroundProtocol.formatTelemetry(telemetry, true));
                    }
                } else if (hasTel) {
                    renderPeerDiagnostics(s, telemetry);
                }
            }
            if (capturingCalId != 0) {
                showCalBanner(SurroundCalibration.progress(System.nanoTime(),
                        capturingStartNs, capturingDurationMs), InlineBannerView.TONE_DEEP);
            }
            main.postDelayed(this, TELEMETRY_PERIOD_MS);
        }
    };

    @Override
    public void onCreate(@Nullable Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        Context ctx = requireContext();
        cache = SurroundDeviceCache.forContext(ctx);
        deviceKey = SurroundDeviceCache.deviceKey(Build.MANUFACTURER, Build.MODEL);
        mic = new SurroundMicCalibrator(ctx);

        pickAudio = registerForActivityResult(new ActivityResultContracts.OpenDocument(), this::onFilePicked);
        micPermission = registerForActivityResult(new ActivityResultContracts.RequestPermission(), granted -> {
            if (!isAdded() || getContext() == null) return;
            if (granted && service != null) {
                showServiceResult(service.requestCalibration(), true);
            } else if (!granted) {
                showCalBanner(getString(R.string.surround_mic_denied), InlineBannerView.TONE_ERROR);
            }
        });
    }

    @Nullable
    @Override
    public View onCreateView(@NonNull LayoutInflater inflater, @Nullable ViewGroup container,
                             @Nullable Bundle savedInstanceState) {
        return inflater.inflate(R.layout.surround_activity, container, false);
    }

    @Override
    public void onViewCreated(@NonNull View view, @Nullable Bundle savedInstanceState) {
        super.onViewCreated(view, savedInstanceState);
        bindViews(view);

        available = NativeSurroundEngine.isAvailable();
        if (!available) {
            unavailableBanner.show(SurroundProtocol.NOT_AVAILABLE_MESSAGE, null, InlineBannerView.TONE_ERROR);
            idleCard.setEnabled(false);
            setEnabledRecursive(idleCard, false);
            return;
        }
        wireControls();
        refresh();
    }

    private void bindViews(View root) {
        livePill = root.findViewById(R.id.surround_live);
        unavailableBanner = root.findViewById(R.id.surround_unavailable_banner);

        // Idle
        idleCard = root.findViewById(R.id.surround_idle_card);
        modePeer = root.findViewById(R.id.surround_mode_peer);
        modeHost = root.findViewById(R.id.surround_mode_host);
        modePeerDesc = root.findViewById(R.id.surround_mode_peer_desc);
        modeHostDesc = root.findViewById(R.id.surround_mode_host_desc);
        idleHostOptions = root.findViewById(R.id.surround_idle_host_options);
        idleAdvancedToggle = root.findViewById(R.id.surround_idle_advanced_toggle);
        idleHostAdvanced = root.findViewById(R.id.surround_idle_host_advanced);
        hostName = root.findViewById(R.id.surround_host_name);
        hostModeSpinner = root.findViewById(R.id.surround_host_mode);
        bassMgmt = root.findViewById(R.id.surround_bass_mgmt);
        virtual51 = root.findViewById(R.id.surround_virtual51);
        idleErrorBanner = root.findViewById(R.id.surround_idle_error);
        startStopBtn = root.findViewById(R.id.surround_start_stop);
        startStopProgress = root.findViewById(R.id.surround_start_stop_progress);
        startStopLabel = root.findViewById(R.id.surround_start_stop_label);

        // Host
        hostSection = root.findViewById(R.id.surround_host_section);
        hostStatus = root.findViewById(R.id.surround_host_status);
        hostMessage = root.findViewById(R.id.surround_host_message);
        hostStopBtn = root.findViewById(R.id.surround_host_stop);
        hostStopProgress = root.findViewById(R.id.surround_host_stop_progress);
        hostStopLabel = root.findViewById(R.id.surround_host_stop_label);
        pairingBlock = root.findViewById(R.id.surround_pairing_block);
        hostIpView = root.findViewById(R.id.surround_host_ip);
        pairingCode = root.findViewById(R.id.surround_pairing_code);
        rotateCode = root.findViewById(R.id.surround_rotate_code);
        hostLocalAudioBanner = root.findViewById(R.id.surround_host_local_audio_banner);
        hostFaultBanner = root.findViewById(R.id.surround_host_fault_banner);
        formatBadge = root.findViewById(R.id.surround_format_badge);
        trackNameView = root.findViewById(R.id.surround_track_name);
        trackElapsedView = root.findViewById(R.id.surround_track_elapsed);
        hostStreamInfo = root.findViewById(R.id.surround_host_stream_info);
        pickFile = root.findViewById(R.id.surround_pick_file);
        sourceErrorBanner = root.findViewById(R.id.surround_source_error_banner);
        hostVirtual51Row = root.findViewById(R.id.surround_host_virtual51_row);
        hostVirtual51Pill = root.findViewById(R.id.surround_host_virtual51_pill);
        hostHintBanner = root.findViewById(R.id.surround_host_hint_banner);
        hostDeliveryBanner = root.findViewById(R.id.surround_host_delivery_banner);
        hostMap = root.findViewById(R.id.surround_host_map);
        noSpeakersHint = root.findViewById(R.id.surround_no_speakers_hint);
        rosterTitle = root.findViewById(R.id.surround_roster_title);
        rosterList = root.findViewById(R.id.surround_roster_list);
        hostCalibrateBtn = root.findViewById(R.id.surround_host_calibrate_btn);
        hostCalBanner = root.findViewById(R.id.surround_host_cal_banner);
        hostCalResults = root.findViewById(R.id.surround_host_cal_results);
        hostAdvancedToggle = root.findViewById(R.id.surround_host_advanced_toggle);
        hostAdvanced = root.findViewById(R.id.surround_host_advanced);
        hostTelemetry = root.findViewById(R.id.surround_host_telemetry);

        // Speaker
        peerSection = root.findViewById(R.id.surround_peer_section);
        peerStatus = root.findViewById(R.id.surround_peer_status);
        peerMessage = root.findViewById(R.id.surround_peer_message);
        peerStopBtn = root.findViewById(R.id.surround_peer_stop);
        peerStopProgress = root.findViewById(R.id.surround_peer_stop_progress);
        peerStopLabel = root.findViewById(R.id.surround_peer_stop_label);
        peerErrorBanner = root.findViewById(R.id.surround_peer_error_banner);
        connectCardTitle = root.findViewById(R.id.surround_connect_card_title);
        connectedSummary = root.findViewById(R.id.surround_connected_summary);
        connectPanel = root.findViewById(R.id.surround_connect_panel);
        connectErrorBanner = root.findViewById(R.id.surround_connect_error_banner);
        connectBtn = root.findViewById(R.id.surround_connect);
        peerActiveCard = root.findViewById(R.id.surround_peer_active_card);
        roleText = root.findViewById(R.id.surround_role);
        peerDiagnosisBanner = root.findViewById(R.id.surround_peer_diagnosis_banner);
        peerSilentBanner = root.findViewById(R.id.surround_peer_silent_banner);
        peerMap = root.findViewById(R.id.surround_peer_map);
        anyRole = root.findViewById(R.id.surround_any_role);
        peerTuningCard = root.findViewById(R.id.surround_peer_tuning_card);
        calibrateBtn = root.findViewById(R.id.surround_calibrate);
        calBanner = root.findViewById(R.id.surround_cal_banner);
        nudgeMinus = root.findViewById(R.id.surround_nudge_minus);
        nudgePlus = root.findViewById(R.id.surround_nudge_plus);
        nudgeValue = root.findViewById(R.id.surround_nudge_value);
        nudgeErrorBanner = root.findViewById(R.id.surround_nudge_error_banner);
        latencyMs = root.findViewById(R.id.surround_latency_ms);
        latencySave = root.findViewById(R.id.surround_latency_save);
        peerAdvancedToggle = root.findViewById(R.id.surround_peer_advanced_toggle);
        peerAdvanced = root.findViewById(R.id.surround_peer_advanced);
        peerTelemetry = root.findViewById(R.id.surround_telemetry);

        bitperfectNote = root.findViewById(R.id.surround_bitperfect_note);
    }

    private void wireControls() {
        updateSegmentedStyles();

        pairingCode.setInputMode(false);
        pairingCode.setShowCopyButton(true);

        hostLocalAudioBanner.show(
                getString(R.string.surround_host_no_local_audio),
                null,
                InlineBannerView.TONE_WARNING);

        connectPanel.setRequiresPairingCode(true);
        connectPanel.setOnScanListener(() -> {
            connectErrorBanner.hide();
            if (service != null) {
                int rc = service.startDiscovery(DISCOVERY_TIMEOUT_MS);
                if (rc != SurroundProtocol.OK) {
                    connectErrorBanner.show(SurroundProtocol.errorMessage(rc), null, InlineBannerView.TONE_ERROR);
                }
            }
        });

        String[] modes = new String[HOST_MODES.length];
        for (int i = 0; i < modes.length; i++) modes[i] = SurroundProtocol.modeName(HOST_MODES[i]);
        ArrayAdapter<String> ma = new ArrayAdapter<>(hostModeSpinner.getContext(),
                android.R.layout.simple_spinner_item, modes);
        ma.setDropDownViewResource(android.R.layout.simple_spinner_dropdown_item);
        hostModeSpinner.setAdapter(ma);
        hostModeSpinner.setSelection(1); // PCM 24-bit
        hostName.setText(deviceName());

        idleAdvancedToggle.setOnClickListener(v -> {
            idleAdvancedOpen = !idleAdvancedOpen;
            idleHostAdvanced.setVisibility(idleAdvancedOpen ? View.VISIBLE : View.GONE);
        });

        View.OnClickListener fold = v -> {
            advancedOpen = !advancedOpen;
            renderAdvancedFold();
        };
        peerAdvancedToggle.setOnClickListener(fold);
        hostAdvancedToggle.setOnClickListener(fold);
        renderAdvancedFold();

        modePeer.setOnCheckedChangeListener((b, c) -> {
            if (c) b.performHapticFeedback(HapticFeedbackConstants.CLOCK_TICK);
            refresh();
        });
        modeHost.setOnCheckedChangeListener((b, c) -> {
            if (c) b.performHapticFeedback(HapticFeedbackConstants.CLOCK_TICK);
            refresh();
        });

        startStopBtn.setOnClickListener(v -> onStartStop(false));
        hostStopBtn.setOnClickListener(v -> onStartStop(true));
        peerStopBtn.setOnClickListener(v -> onStartStop(true));

        connectBtn.setOnClickListener(v -> onConnect());
        anyRole.setOnClickListener(v -> requestPosition(SurroundProtocol.ROLE_ANY));

        nudgeMinus.setOnClickListener(v -> {
            v.performHapticFeedback(HapticFeedbackConstants.CLOCK_TICK);
            nudge(-1);
        });
        nudgePlus.setOnClickListener(v -> {
            v.performHapticFeedback(HapticFeedbackConstants.CLOCK_TICK);
            nudge(+1);
        });
        latencySave.setOnClickListener(v -> saveLatency());

        rotateCode.setOnClickListener(v -> {
            v.performHapticFeedback(HapticFeedbackConstants.CONTEXT_CLICK);
            if (service != null) showServiceResult(service.hostRotateCode(), false);
        });
        pickFile.setOnClickListener(v -> pickAudio.launch(new String[]{"audio/*"}));
        hostVirtual51Row.setOnClickListener(v -> {
            SurroundService s = service;
            if (s == null || phase() == SurroundUi.PHASE_STOPPING) return;
            v.performHapticFeedback(HapticFeedbackConstants.CLOCK_TICK);
            boolean currentlyOn = (s.hostFlags() & SurroundProtocol.HOST_FLAG_UPMIX) != 0;
            pendingRestartVirtual51 = !currentlyOn;
            pendingRestartHost = true;
            virtual51.setChecked(pendingRestartVirtual51);
            s.stopSession();
            refresh();
        });
        hostCalibrateBtn.setOnClickListener(v -> onHostCalibrateClick());
        calibrateBtn.setOnClickListener(v -> onCalibrate());

        int lat = cache.getDeviceLatencyUs(deviceKey);
        if (cache.hasDeviceLatency(deviceKey)) latencyMs.setText(String.valueOf(lat / 1000));
    }

    private void updateSegmentedStyles() {
        Context ctx = getContext();
        if (ctx == null) return;
        int[][] states = new int[][]{
                new int[]{android.R.attr.state_checked},
                new int[]{}
        };
        int[] colors = new int[]{
                ContextCompat.getColor(ctx, R.color.ss_segmented_active_ink),
                ContextCompat.getColor(ctx, R.color.ss_text_body)
        };
        ColorStateList csl = new ColorStateList(states, colors);
        modePeer.setTextColor(csl);
        modeHost.setTextColor(csl);
    }

    private void renderAdvancedFold() {
        peerAdvanced.setVisibility(advancedOpen ? View.VISIBLE : View.GONE);
        hostAdvanced.setVisibility(advancedOpen ? View.VISIBLE : View.GONE);
        String label = advancedOpen
                ? getString(R.string.surround_advanced_hide)
                : getString(R.string.surround_advanced_show);
        peerAdvancedToggle.setText(label);
        hostAdvancedToggle.setText(label);
    }

    /** The phone's own name, else the model. */
    private String deviceName() {
        Context ctx = getContext();
        if (ctx != null) {
            try {
                String n = Settings.Global.getString(ctx.getContentResolver(), Settings.Global.DEVICE_NAME);
                if (n != null && !n.trim().isEmpty()) return n.trim();
            } catch (RuntimeException ignored) {
            }
        }
        return Build.MODEL;
    }

    private void requestPosition(int role) {
        if (service == null) return;
        cache.setPreferredRole(role);
        showServiceResult(service.requestRole(role), true);
    }

    @Override
    public void onStart() {
        super.onStart();
        started = true;
        if (!available) return;
        Context ctx = requireContext();
        bound = ctx.bindService(new Intent(ctx, SurroundService.class), conn, 0);
        if (!isHidden()) {
            startTelemetryTick();
        }
        refresh();
    }

    @Override
    public void onStop() {
        started = false;
        stopTelemetryTick();
        abandonCapture();
        dismissSpeakerSheet();
        if (service != null) service.removeListener(this);
        Context ctx = getContext();
        if (bound && ctx != null) {
            try {
                ctx.unbindService(conn);
            } catch (IllegalArgumentException ignored) {
            }
            bound = false;
        }
        service = null;
        super.onStop();
    }

    @Override
    public void onHiddenChanged(boolean hidden) {
        super.onHiddenChanged(hidden);
        if (!available) return;
        if (hidden) {
            stopTelemetryTick();
            abandonCapture();
            dismissSpeakerSheet();
        } else if (started) {
            Context ctx = getContext();
            if (!bound && ctx != null) {
                bound = ctx.bindService(new Intent(ctx, SurroundService.class), conn, 0);
            }
            startTelemetryTick();
            refresh();
        }
    }

    @Override
    public void onDestroyView() {
        stopTelemetryTick();
        dismissSpeakerSheet();
        super.onDestroyView();
    }

    private void startTelemetryTick() {
        if (ticking) return;
        ticking = true;
        main.post(telemetryTick);
    }

    private void stopTelemetryTick() {
        ticking = false;
        main.removeCallbacks(telemetryTick);
    }

    @Override
    public void onSurroundUpdate() {
        refresh();
    }

    // ------------------------------------------------------------------ calibration (SPEC §13)

    private void onCalibrate() {
        Context ctx = getContext();
        if (service == null || ctx == null) return;
        if (ContextCompat.checkSelfPermission(ctx, Manifest.permission.RECORD_AUDIO)
                != PackageManager.PERMISSION_GRANTED) {
            micPermission.launch(Manifest.permission.RECORD_AUDIO);
            return;
        }
        showCalBanner(getString(R.string.surround_cal_hint), InlineBannerView.TONE_DEEP);
        showServiceResult(service.requestCalibration(), true);
    }

    private void onHostCalibrateClick() {
        SurroundService s = service;
        if (s == null) return;
        int[] ids = s.rosterIds();
        int[] roles = s.rosterRoles();
        int idx = SurroundUi.firstCalibratablePeerIndex(ids, roles);
        if (idx < 0) {
            boolean streaming = s.state() == SurroundProtocol.STATE_HOST_STREAMING
                    || s.state() == SurroundProtocol.STATE_HOST_CALIBRATING;
            String msg = SurroundUi.hostCalibrationRefusal(
                    SurroundProtocol.ERR_INVALID_STATE, streaming, false,
                    s.state() == SurroundProtocol.STATE_HOST_CALIBRATING);
            hostCalBanner.show(msg, null, InlineBannerView.TONE_ERROR);
            return;
        }
        s.hostStartCalibration(ids[idx]);
    }

    @Override
    public boolean onCalibrationArm(int calId, long captureStartNs, int durationMs) {
        Context ctx = getContext();
        if (!isAdded() || isHidden() || ctx == null) return false;
        if (ContextCompat.checkSelfPermission(ctx, Manifest.permission.RECORD_AUDIO)
                != PackageManager.PERMISSION_GRANTED) {
            return false;
        }
        final SurroundService s = service;
        if (s == null) return false;
        capturingCalId = calId;
        capturingStartNs = captureStartNs;
        capturingDurationMs = durationMs;
        mic.start(calId, captureStartNs, durationMs, (id, pcm, firstNs) -> {
            s.submitCalibration(id, pcm, firstNs);
            main.post(() -> {
                if (capturingCalId == id) capturingCalId = 0;
            });
        });
        return true;
    }

    private void abandonCapture() {
        int id = capturingCalId;
        if (id == 0) return;
        capturingCalId = 0;
        mic.cancel();
        SurroundService s = service;
        if (s != null) s.submitCalibration(id, new short[0], 0);
    }

    // ------------------------------------------------------------------ actions

    private int phase() {
        SurroundService s = service;
        if (s != null) return s.sessionPhase();
        return SurroundService.isActive() ? SurroundUi.PHASE_STARTING : SurroundUi.PHASE_IDLE;
    }

    private void onStartStop(boolean fromActiveStopButton) {
        SurroundService s = service;
        int phase = phase();
        if (phase == SurroundUi.PHASE_STOPPING) return;
        if (SurroundUi.buttonStops(phase) || fromActiveStopButton) {
            pendingRestartHost = false;
            abandonCapture();
            dismissSpeakerSheet();
            if (s != null) s.stopSession();
            else {
                Context ctx = getContext();
                if (ctx != null) SurroundService.stop(ctx);
            }
            refresh();
            return;
        }
        startSelectedSession();
    }

    private void startSelectedSession() {
        Context ctx = getContext();
        if (ctx == null) return;
        idleErrorBanner.hide();
        int rc;
        if (modeHost.isChecked()) {
            int pos = Math.max(0, hostModeSpinner.getSelectedItemPosition());
            String name = hostName.getText().toString().trim();
            rc = SurroundService.start(ctx, SurroundService.MODE_HOST,
                    name.isEmpty() ? deviceName() : name,
                    HOST_MODES[Math.min(pos, HOST_MODES.length - 1)],
                    SurroundProtocol.hostFlags(bassMgmt.isChecked(), virtual51.isChecked()));
        } else {
            rc = SurroundService.start(ctx, SurroundService.MODE_PEER, deviceName(), 0, 0);
        }
        if (rc != SurroundProtocol.OK) {
            idleErrorBanner.show(SurroundProtocol.errorMessage(rc), null, InlineBannerView.TONE_ERROR);
        } else if (!bound) {
            bound = ctx.bindService(new Intent(ctx, SurroundService.class), conn, 0);
        }
        refresh();
    }

    private void onConnect() {
        SurroundService s = service;
        if (s == null) return;
        int st = s.state();
        boolean session = isPeerSessionState(st);
        if (session) {
            showServiceResult(s.disconnect(), true);
            return;
        }
        connectErrorBanner.hide();
        connectPanel.getPairingCodeView().clearError();

        String ip = connectPanel.getIp();
        String c = connectPanel.getCode();
        if (!SurroundProtocol.isValidIpv4(ip)) {
            connectPanel.openManualIp();
            connectErrorBanner.show(
                    "Enter the host's IPv4 address (for example 192.168.1.20).",
                    null,
                    InlineBannerView.TONE_ERROR);
            return;
        }
        if (!SurroundProtocol.isValidCode6(c)) {
            connectPanel.getPairingCodeView().setError("Enter the 6-digit code");
            connectErrorBanner.show(
                    "Enter the 6-digit pairing code shown on the host.",
                    null,
                    InlineBannerView.TONE_ERROR);
            return;
        }
        connectPanel.saveRecentIp(ip);
        showServiceResult(s.connect(ip, c), true);
    }

    private void nudge(int dir) {
        nudgeErrorBanner.hide();
        int prev = cache.getNudgeUs(deviceKey);
        int next = SurroundProtocol.nudgeStep(prev, dir);
        SurroundService s = service;
        int roleOff = s != null ? s.roleOffsetUs() : 0;
        if (!SurroundProtocol.offsetsFit(roleOff, next)) {
            nudgeErrorBanner.show(SurroundProtocol.OFFSET_LIMIT_MESSAGE, null, InlineBannerView.TONE_ERROR);
            return;
        }
        cache.setNudgeUs(deviceKey, next);
        if (s != null && s.hasEngine() && s.mode() == SurroundService.MODE_PEER) {
            int rc = s.setOffsets(next, cache.getDeviceLatencyUs(deviceKey));
            if (rc == SurroundProtocol.ERR_INVALID_ARG) {
                cache.setNudgeUs(deviceKey, prev);
                nudgeErrorBanner.show(SurroundProtocol.OFFSET_LIMIT_MESSAGE, null, InlineBannerView.TONE_ERROR);
            } else if (rc != SurroundProtocol.OK) {
                nudgeErrorBanner.show(SurroundProtocol.errorMessage(rc), null, InlineBannerView.TONE_ERROR);
            }
        }
        nudgeValue.setText(SurroundProtocol.formatOffsetMs(cache.getNudgeUs(deviceKey)));
    }

    private void saveLatency() {
        nudgeErrorBanner.hide();
        String t = latencyMs.getText().toString().trim();
        long ms;
        try {
            ms = t.isEmpty() ? 0 : Long.parseLong(t);
        } catch (NumberFormatException e) {
            nudgeErrorBanner.show("Enter a device delay between 0 and 200 ms.", null, InlineBannerView.TONE_ERROR);
            return;
        }
        int us = cache.setDeviceLatencyUs(deviceKey, ms * 1000L);
        latencyMs.setText(String.valueOf(us / 1000));
        SurroundService s = service;
        if (s != null && s.hasEngine() && s.mode() == SurroundService.MODE_PEER) {
            int rc = s.setOffsets(cache.getNudgeUs(deviceKey), us);
            if (rc != SurroundProtocol.OK) {
                nudgeErrorBanner.show(SurroundProtocol.errorMessage(rc), null, InlineBannerView.TONE_ERROR);
            }
        }
    }

    private void onFilePicked(Uri uri) {
        if (uri == null) return;
        SurroundService s = service;
        if (s == null) {
            pendingPick = uri;
            return;
        }
        Context ctx = getContext();
        if (ctx == null) {
            pendingPick = uri;
            return;
        }
        String mime = null, name = null;
        try {
            mime = ctx.getContentResolver().getType(uri);
            try (android.database.Cursor c = ctx.getContentResolver().query(uri,
                    new String[]{android.provider.OpenableColumns.DISPLAY_NAME}, null, null, null)) {
                if (c != null && c.moveToFirst()) name = c.getString(0);
            }
        } catch (RuntimeException ignored) {
        }
        String problem = SurroundUi.sourceProblem(mime, name);
        if (problem != null) {
            s.setSourceMessage(problem);
            return;
        }
        showServiceResult(s.hostSetSourceFile(uri, name), false);
    }

    private void showServiceResult(int rc, boolean peer) {
        if (rc == SurroundProtocol.OK) return;
        String msg = SurroundProtocol.errorMessage(rc);
        if (peer) {
            peerErrorBanner.show(msg, null, InlineBannerView.TONE_ERROR);
        } else {
            hostMessage.setText(msg);
            hostMessage.setVisibility(View.VISIBLE);
        }
    }

    // ------------------------------------------------------------------ rendering

    private void refresh() {
        if (!available || !isAdded() || getView() == null || getContext() == null) return;
        SurroundService s = service;
        int phase = phase();
        boolean running = s != null && s.hasEngine();

        if (pendingRestartHost && phase == SurroundUi.PHASE_IDLE) {
            pendingRestartHost = false;
            modeHost.setChecked(true);
            virtual51.setChecked(pendingRestartVirtual51);
            startSelectedSession();
            return;
        }

        boolean hostUi = running ? s.mode() == SurroundService.MODE_HOST : modeHost.isChecked();
        if (running) {
            modeHost.setChecked(hostUi);
            modePeer.setChecked(!hostUi);
        }

        boolean showActiveSections = running || phase == SurroundUi.PHASE_STOPPING;
        idleCard.setVisibility(showActiveSections ? View.GONE : View.VISIBLE);
        hostSection.setVisibility(showActiveSections && hostUi ? View.VISIBLE : View.GONE);
        peerSection.setVisibility(showActiveSections && !hostUi ? View.VISIBLE : View.GONE);

        if (!showActiveSections) {
            renderIdleState(s, phase);
            return;
        }

        if (s == null) return;
        int st = s.state();
        if (hostUi) {
            renderHostActive(s, st, phase);
        } else {
            renderPeerActive(s, st, phase);
        }
    }

    private void renderIdleState(SurroundService s, int phase) {
        Context ctx = requireContext();
        livePill.setVisibility(View.GONE);
        bitperfectNote.setVisibility(View.GONE);

        boolean selectable = SurroundUi.modeSelectable(phase);
        modePeer.setEnabled(selectable);
        modeHost.setEnabled(selectable);

        boolean hostSelected = modeHost.isChecked();
        modePeerDesc.setTextColor(ContextCompat.getColor(ctx,
                hostSelected ? R.color.ss_text_body : R.color.ss_text_primary));
        modeHostDesc.setTextColor(ContextCompat.getColor(ctx,
                hostSelected ? R.color.ss_text_primary : R.color.ss_text_body));
        idleHostOptions.setVisibility(hostSelected ? View.VISIBLE : View.GONE);
        virtual51.setEnabled(selectable);
        hostName.setEnabled(selectable);
        hostModeSpinner.setEnabled(selectable);
        bassMgmt.setEnabled(selectable);

        Typeface semi = ResourcesCompat.getFont(ctx, R.font.figtree_semibold);
        Typeface med = ResourcesCompat.getFont(ctx, R.font.figtree_medium);
        modePeer.setTypeface(hostSelected ? med : semi);
        modeHost.setTypeface(hostSelected ? semi : med);

        // Dimension-locked primary Start / Starting… button
        boolean stoppingOrStarting = phase == SurroundUi.PHASE_STARTING || phase == SurroundUi.PHASE_STOPPING;
        boolean stops = SurroundUi.buttonStops(phase) || phase == SurroundUi.PHASE_STOPPING;
        startStopBtn.setBackgroundResource(stops ? R.drawable.bg_button_red : R.drawable.bg_button_green);
        int ink = ContextCompat.getColor(ctx, stops ? R.color.ss_stop_ink : R.color.ss_accent_teal_ink);
        startStopLabel.setTextColor(ink);
        startStopLabel.setText(phase == SurroundUi.PHASE_STARTING
                ? getString(R.string.surround_starting)
                : SurroundUi.startStopLabel(phase));
        startStopProgress.setIndeterminateTintList(ColorStateList.valueOf(ink));
        startStopProgress.setVisibility(stoppingOrStarting ? View.VISIBLE : View.GONE);
        startStopBtn.setEnabled(SurroundUi.startStopEnabled(phase));

        if (s != null && s.lastError() != SurroundProtocol.OK && !s.message().isEmpty()) {
            idleErrorBanner.show(s.message(), null, InlineBannerView.TONE_ERROR);
        } else {
            idleErrorBanner.hide();
        }
    }

    private void renderHostActive(SurroundService s, int st, int phase) {
        Context ctx = requireContext();
        boolean streaming = st == SurroundProtocol.STATE_HOST_STREAMING
                || st == SurroundProtocol.STATE_HOST_CALIBRATING;
        if (streaming && hostStreamStartedAtMs == 0) {
            hostStreamStartedAtMs = SystemClock.elapsedRealtime();
        } else if (!streaming) {
            hostStreamStartedAtMs = 0;
        }

        // Header live pill
        livePill.setVisibility(View.VISIBLE);
        if (streaming) {
            livePill.setText(R.string.surround_live);
            livePill.setBackgroundResource(R.drawable.ss_well_surface2);
            livePill.setTextColor(ContextCompat.getColor(ctx, R.color.ss_accent_teal_text));
        } else {
            livePill.setText(R.string.surround_active_pill);
            livePill.setBackgroundResource(R.drawable.ss_well_deep);
            livePill.setTextColor(ContextCompat.getColor(ctx, R.color.ss_text_body));
        }

        // Top session card
        hostStatus.setText(SurroundUi.readout(SurroundUi.statusTitle(st)));
        String msg = s.message();
        boolean showMsg = msg != null && !msg.isEmpty() && !msg.equals(SurroundProtocol.stateName(st));
        hostMessage.setText(showMsg ? msg : "");
        hostMessage.setVisibility(showMsg ? View.VISIBLE : View.GONE);

        boolean stopping = phase == SurroundUi.PHASE_STOPPING;
        hostStopBtn.setEnabled(SurroundUi.startStopEnabled(phase));
        hostStopLabel.setText(stopping ? R.string.surround_stopping : R.string.surround_stop);
        hostStopProgress.setVisibility(stopping ? View.VISIBLE : View.GONE);

        String code6 = s.pairingCode();
        boolean showCode = code6 != null && !code6.isEmpty();
        pairingBlock.setVisibility(showCode ? View.VISIBLE : View.GONE);
        if (showCode) {
            String localIp = getLocalIpAddress(ctx);
            if (!localIp.isEmpty()) {
                hostIpView.setText(getString(R.string.surround_hosting_on, localIp));
                hostIpView.setTextColor(ContextCompat.getColor(ctx, R.color.ss_text_primary));
            } else {
                hostIpView.setText(R.string.surround_no_network_ip);
                hostIpView.setTextColor(ContextCompat.getColor(ctx, R.color.ss_text_hint));
            }
            pairingCode.setHostIp(localIp);
            pairingCode.setShowCopyButton(true);
            pairingCode.setCode(code6);
        }
        rotateCode.setEnabled(!stopping);

        boolean fault = st == SurroundProtocol.STATE_HOST_LISTENING
                && s.lastError() == SurroundProtocol.ERR_AUDIO_DEVICE;
        if (fault) {
            hostFaultBanner.show(
                    SurroundProtocol.CLOCK_FAULT_MESSAGE,
                    null,
                    InlineBannerView.TONE_ERROR,
                    getString(R.string.surround_host_retry),
                    v -> showServiceResult(s.hostRestart(), false),
                    false);
        } else {
            hostFaultBanner.hide();
        }

        // Track & delivery
        boolean hasTel = s.getTelemetry(telemetry) == SurroundProtocol.OK;
        renderHostTrackAndDelivery(s, hasTel);
        if (hasTel) {
            hostTelemetry.setText(SurroundProtocol.formatTelemetry(telemetry, true));
        }

        // Virtual 5.1 status & silent role warning
        boolean upmix = (s.hostFlags() & SurroundProtocol.HOST_FLAG_UPMIX) != 0;
        hostVirtual51Row.setEnabled(!stopping);
        if (upmix) {
            hostVirtual51Pill.setText(R.string.surround_virtual51_on);
            hostVirtual51Pill.setBackgroundResource(R.drawable.ss_well_brass);
            hostVirtual51Pill.setTextColor(ContextCompat.getColor(ctx, R.color.ss_accent_brass_deep_ink));
        } else {
            hostVirtual51Pill.setText(R.string.surround_virtual51_off);
            hostVirtual51Pill.setBackgroundResource(R.drawable.ss_well_surface2);
            hostVirtual51Pill.setTextColor(ContextCompat.getColor(ctx, R.color.ss_text_body));
        }

        int[] rosterRoles = s.rosterRoles();
        String silentBannerText = SurroundUi.silentRoleBannerText(streaming, upmix, rosterRoles);
        if (!silentBannerText.isEmpty()) {
            hostHintBanner.show(
                    silentBannerText,
                    null,
                    InlineBannerView.TONE_WARNING,
                    getString(R.string.surround_turn_on),
                    v -> {
                        pendingRestartVirtual51 = true;
                        pendingRestartHost = true;
                        virtual51.setChecked(true);
                        s.stopSession();
                        refresh();
                    },
                    false);
        } else {
            hostHintBanner.hide();
        }

        // RoomMapView & Roster
        hostMap.setNames(SurroundUi.namesByRole(rosterRoles, s.rosterNames()));
        hostMap.setActive(streaming);
        hostMap.setHostInteractive(true, this::onHostMapTap);
        renderRoster(s);

        // Calibration
        String calMsg = s.calibrationMessage();
        if (calMsg != null && !calMsg.isEmpty()) {
            String lower = calMsg.toLowerCase(Locale.ROOT);
            boolean calErr = lower.contains("abort")
                    || lower.contains("needs")
                    || lower.contains("running")
                    || lower.contains("microphone")
                    || lower.contains("refused")
                    || lower.contains("failed");
            hostCalBanner.show(calMsg, null, calErr ? InlineBannerView.TONE_ERROR : InlineBannerView.TONE_DEEP);
        } else {
            hostCalBanner.hide();
        }

        StringBuilder lines = new StringBuilder();
        for (String l : s.calibrationLines()) {
            if (lines.length() > 0) lines.append('\n');
            lines.append(l);
        }
        String calText = lines.toString().trim();
        hostCalResults.setText(calText);
        hostCalResults.setVisibility(calText.isEmpty() ? View.GONE : View.VISIBLE);

        bitperfectNote.setVisibility(View.VISIBLE);
    }

    private void renderHostTrackAndDelivery(SurroundService s, boolean hasTel) {
        if (!isAdded() || getContext() == null) return;
        String info = s.hostStreamInfo();
        String trackName = SurroundUi.extractHostTrackName(info);
        String elapsed = SurroundUi.extractHostTrackElapsed(info);
        String receiving = SurroundUi.extractHostReceivingLine(info);
        String sourceErr = SurroundUi.extractHostSourceError(info);

        boolean hasTrack = !trackName.isEmpty();
        trackNameView.setText(hasTrack ? trackName : getString(R.string.surround_nothing_playing));
        String badge = SurroundUi.formatBadge(trackName);
        if (!badge.isEmpty()) {
            formatBadge.setText(badge);
            formatBadge.setVisibility(View.VISIBLE);
        } else {
            formatBadge.setVisibility(View.GONE);
        }

        if (!elapsed.isEmpty()) {
            trackElapsedView.setText(elapsed);
            trackElapsedView.setVisibility(View.VISIBLE);
        } else {
            trackElapsedView.setVisibility(View.GONE);
        }

        hostStreamInfo.setText(receiving.isEmpty()
                ? getString(R.string.surround_nothing_playing_hint)
                : receiving);
        pickFile.setText(hasTrack ? R.string.surround_change_track : R.string.surround_pick_file);

        if (!sourceErr.isEmpty()) {
            boolean opening = sourceErr.startsWith("Opening ");
            sourceErrorBanner.show(
                    sourceErr,
                    null,
                    opening ? InlineBannerView.TONE_DEEP : InlineBannerView.TONE_ERROR,
                    null,
                    null,
                    !opening);
            View dismissBtn = sourceErrorBanner.findViewById(R.id.bannerDismiss);
            if (dismissBtn != null && !opening) {
                dismissBtn.setOnClickListener(v -> {
                    sourceErrorBanner.hide();
                    if (service != null) service.setSourceMessage("");
                });
            }
        } else {
            sourceErrorBanner.hide();
        }

        boolean streaming = s.state() == SurroundProtocol.STATE_HOST_STREAMING
                || s.state() == SurroundProtocol.STATE_HOST_CALIBRATING;
        int held = 0;
        int[] roles = s.rosterRoles();
        for (int r : roles) {
            if (r != SurroundProtocol.ROLE_STANDBY) held++;
        }
        long elapsedMs = hostStreamStartedAtMs == 0 ? 0 : SystemClock.elapsedRealtime() - hostStreamStartedAtMs;
        String deliveryWarn = hasTel
                ? SurroundUi.hostDeliveryWarning(streaming, elapsedMs, held, telemetry[SurroundProtocol.T_PKTS])
                : "";
        if (!deliveryWarn.isEmpty()) {
            String diag = getString(R.string.surround_host_udp_diag,
                    SurroundProtocol.PORT_AUDIO, telemetry[SurroundProtocol.T_PKTS]);
            hostDeliveryBanner.show(deliveryWarn, diag, InlineBannerView.TONE_ERROR);
            boolean[] stalled = new boolean[6];
            for (int r : roles) {
                if (r >= 0 && r < 6) stalled[r] = true;
            }
            hostMap.setStalledRoles(stalled);
        } else {
            hostDeliveryBanner.hide();
            hostMap.setStalledRoles(null);
        }
    }

    private void renderPeerActive(SurroundService s, int st, int phase) {
        Context ctx = requireContext();
        boolean playing = st == SurroundProtocol.STATE_STREAMING || st == SurroundProtocol.STATE_CALIBRATING;
        boolean session = isPeerSessionState(st);
        boolean authed = st == SurroundProtocol.STATE_CONNECTED
                || st == SurroundProtocol.STATE_STREAMING
                || st == SurroundProtocol.STATE_CALIBRATING;

        if (playing && peerStreamStartedAtMs == 0) {
            peerStreamStartedAtMs = SystemClock.elapsedRealtime();
        } else if (!playing) {
            peerStreamStartedAtMs = 0;
        }

        // Detect scan completion with empty results
        if (lastPeerState == SurroundProtocol.STATE_DISCOVERING
                && st != SurroundProtocol.STATE_DISCOVERING
                && s.discovered().isEmpty()) {
            connectPanel.notifyScanFinishedEmpty();
        }
        lastPeerState = st;

        // Live pill
        livePill.setVisibility(View.VISIBLE);
        if (playing) {
            livePill.setText(R.string.surround_live);
            livePill.setBackgroundResource(R.drawable.ss_well_surface2);
            livePill.setTextColor(ContextCompat.getColor(ctx, R.color.ss_accent_teal_text));
        } else {
            livePill.setText(R.string.surround_active_pill);
            livePill.setBackgroundResource(R.drawable.ss_well_deep);
            livePill.setTextColor(ContextCompat.getColor(ctx, R.color.ss_text_body));
        }

        // Session header card
        peerStatus.setText(SurroundUi.readout(SurroundUi.statusTitle(st)));
        String msg = s.message();
        boolean isErr = s.lastError() != SurroundProtocol.OK
                || st == SurroundProtocol.STATE_ERROR
                || st == SurroundProtocol.STATE_DISCONNECTED;
        if (isErr && msg != null && !msg.isEmpty()) {
            peerErrorBanner.show(msg, null, InlineBannerView.TONE_ERROR);
            peerMessage.setVisibility(View.GONE);
        } else {
            peerErrorBanner.hide();
            boolean showMsg = msg != null && !msg.isEmpty() && !msg.equals(SurroundProtocol.stateName(st));
            peerMessage.setText(showMsg ? msg : "");
            peerMessage.setVisibility(showMsg ? View.VISIBLE : View.GONE);
        }

        boolean stopping = phase == SurroundUi.PHASE_STOPPING;
        peerStopBtn.setEnabled(SurroundUi.startStopEnabled(phase));
        peerStopLabel.setText(stopping ? R.string.surround_stopping : R.string.surround_stop);
        peerStopProgress.setVisibility(stopping ? View.VISIBLE : View.GONE);

        // ConnectPanelView card (Pairing -> Active state collapse)
        if (authed) {
            connectCardTitle.setText(R.string.surround_connected_host_title);
            String ip = connectPanel.getIp();
            connectedSummary.setText(ip.isEmpty()
                    ? getString(R.string.surround_connected_host_summary)
                    : getString(R.string.surround_connected_host_ip, ip));
            connectedSummary.setVisibility(View.VISIBLE);
            connectPanel.setVisibility(View.GONE);
        } else {
            connectCardTitle.setText(R.string.surround_find_pair_title);
            connectedSummary.setVisibility(View.GONE);
            connectPanel.setVisibility(View.VISIBLE);
            connectPanel.setEnabled(!session && !stopping);
            renderDiscoveredHosts(s.discovered());
        }

        connectBtn.setEnabled(!stopping);
        connectBtn.setText(session ? R.string.surround_disconnect : R.string.surround_connect);
        if (session) {
            connectBtn.setBackgroundResource(R.drawable.bg_button_red);
            connectBtn.setTextColor(ContextCompat.getColor(ctx, R.color.ss_stop_ink));
        } else {
            connectBtn.setBackgroundResource(R.drawable.bg_button_green);
            connectBtn.setTextColor(ContextCompat.getColor(ctx, R.color.ss_accent_teal_ink));
        }

        // Active Speaker & Calibration cards (shown once authenticated)
        peerActiveCard.setVisibility(authed ? View.VISIBLE : View.GONE);
        peerTuningCard.setVisibility(authed ? View.VISIBLE : View.GONE);
        bitperfectNote.setVisibility(authed ? View.VISIBLE : View.GONE);

        if (!authed) return;

        int role = s.role();
        roleText.setText(SurroundUi.roleBadgeText(role));

        boolean allowRoleSwitch = (st == SurroundProtocol.STATE_CONNECTED
                || st == SurroundProtocol.STATE_STREAMING);
        anyRole.setEnabled(allowRoleSwitch);
        peerMap.setSelf(role);
        peerMap.setActive(playing);
        peerMap.setInteractive(allowRoleSwitch, allowRoleSwitch ? this::requestPosition : null);

        boolean hasTel = s.getTelemetry(telemetry) == SurroundProtocol.OK;
        if (hasTel) {
            renderPeerDiagnostics(s, telemetry);
        } else {
            peerDiagnosisBanner.show(SurroundUi.positionLine(role), null, InlineBannerView.TONE_DEEP);
        }

        // Stereo-silent warning if holding FC/LFE/SL/SR while host plays
        long epoch = hasTel ? telemetry[SurroundProtocol.T_EPOCH] : 0;
        long key = (epoch << 8) | (role & 0xFFL);
        String silentHint = SurroundUi.peerSilentRoleHint(playing, role);
        if (!silentHint.isEmpty() && peerSilentDismissedKey != key) {
            peerSilentBanner.show(silentHint, null, InlineBannerView.TONE_WARNING, null, null, true);
            View dismissBtn = peerSilentBanner.findViewById(R.id.bannerDismiss);
            if (dismissBtn != null) {
                dismissBtn.setOnClickListener(v -> {
                    peerSilentDismissedKey = key;
                    peerSilentBanner.hide();
                });
            }
        } else {
            peerSilentBanner.hide();
        }

        calibrateBtn.setEnabled(allowRoleSwitch && capturingCalId == 0);
        nudgeValue.setText(SurroundProtocol.formatOffsetMs(cache.getNudgeUs(deviceKey)));
        if (capturingCalId == 0) {
            String calMsg = s.calibrationMessage();
            if (calMsg != null && !calMsg.isEmpty()) {
                String lower = calMsg.toLowerCase(Locale.ROOT);
                boolean calErr = lower.contains("refused")
                        || lower.contains("failed")
                        || lower.contains("timed out")
                        || lower.contains("abort")
                        || lower.contains("cancelled")
                        || lower.contains("needs");
                showCalBanner(calMsg, calErr ? InlineBannerView.TONE_ERROR : InlineBannerView.TONE_DEEP);
            } else {
                calBanner.hide();
            }
        }
    }

    private void renderPeerDiagnostics(SurroundService s, long[] t) {
        if (!isAdded() || getContext() == null) return;
        String diag = s.peerDiagnosis(t);
        String caption = SurroundUi.peerTelemetryCaption(t);
        boolean isProblem = diag != null && diag.startsWith("Problem:");
        if (diag != null && !diag.isEmpty()) {
            peerDiagnosisBanner.show(
                    diag,
                    caption,
                    isProblem ? InlineBannerView.TONE_ERROR : InlineBannerView.TONE_DEEP);
        } else {
            peerDiagnosisBanner.hide();
        }

        int role = s.role();
        boolean[] stalled = new boolean[6];
        long pkts = t[SurroundProtocol.T_PKTS];
        boolean clock = t[SurroundProtocol.T_CLOCK_LOCKED] != 0;
        long streamMs = peerStreamStartedAtMs == 0 ? 0 : SystemClock.elapsedRealtime() - peerStreamStartedAtMs;
        if (role >= 0 && role < 6 && (isProblem
                || (s.state() == SurroundProtocol.STATE_STREAMING && streamMs > 3000 && (pkts == 0 || !clock)))) {
            stalled[role] = true;
        }
        peerMap.setStalledRoles(stalled);

        String fullTel = SurroundProtocol.formatTelemetry(t, false) + "\n" + SurroundUi.peerDiagnostics(t);
        peerTelemetry.setText(fullTel);
    }

    private void renderDiscoveredHosts(List<SurroundProtocol.DiscoveredHost> hosts) {
        if (hosts == null || hosts.isEmpty()) {
            connectPanel.showDiscoveredHosts(null);
            return;
        }
        List<ConnectPanelView.HostEntry> entries = new ArrayList<>(hosts.size());
        for (SurroundProtocol.DiscoveredHost h : hosts) {
            entries.add(new ConnectPanelView.HostEntry(h.label(), h.replyIp, h.isCompatible()));
        }
        connectPanel.showDiscoveredHosts(entries);
    }

    private void renderRoster(SurroundService s) {
        Context ctx = getContext();
        if (ctx == null) return;
        rosterList.removeAllViews();
        int[] ids = s.rosterIds();
        int[] roles = s.rosterRoles();
        String[] names = s.rosterNames();
        int n = Math.min(ids.length, Math.min(roles.length, names.length));
        rosterTitle.setVisibility(n > 0 ? View.VISIBLE : View.GONE);
        noSpeakersHint.setVisibility(n > 0 ? View.GONE : View.VISIBLE);

        float d = getResources().getDisplayMetrics().density;
        int padH = Math.round(14 * d);
        int padV = Math.round(12 * d);
        int gap = Math.round(8 * d);

        for (int i = 0; i < n; i++) {
            final int id = ids[i];
            final int role = roles[i];
            final String speakerName = (names[i] == null || names[i].isEmpty()) ? "Speaker" : names[i];

            LinearLayout row = new LinearLayout(ctx);
            row.setOrientation(LinearLayout.HORIZONTAL);
            row.setGravity(android.view.Gravity.CENTER_VERTICAL);
            row.setBackgroundResource(R.drawable.ss_well_surface2);
            row.setMinimumHeight(Math.round(48 * d));
            row.setPadding(padH, padV, padH, padV);
            row.setClickable(true);
            row.setFocusable(true);
            row.setOnClickListener(v -> showSpeakerSheet(id, role, speakerName));

            LinearLayout who = new LinearLayout(ctx);
            who.setOrientation(LinearLayout.VERTICAL);

            TextView nameView = new TextView(ctx);
            nameView.setTypeface(ResourcesCompat.getFont(ctx, R.font.figtree_semibold));
            nameView.setTextColor(ContextCompat.getColor(ctx, R.color.ss_text_primary));
            nameView.setTextSize(15);
            nameView.setText(speakerName);

            TextView roleView = new TextView(ctx);
            roleView.setTypeface(ResourcesCompat.getFont(ctx, R.font.figtree_regular));
            boolean hasRole = role != SurroundProtocol.ROLE_STANDBY;
            roleView.setTextColor(ContextCompat.getColor(ctx,
                    hasRole ? R.color.ss_text_body : R.color.ss_stop_ink));
            roleView.setTextSize(13);
            roleView.setText(SurroundUi.speakerSheetRoleLabel(role));

            who.addView(nameView);
            who.addView(roleView);
            row.addView(who, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));

            TextView actionHint = new TextView(ctx);
            actionHint.setTypeface(ResourcesCompat.getFont(ctx, R.font.figtree_semibold));
            actionHint.setTextColor(ContextCompat.getColor(ctx, R.color.ss_text_body));
            actionHint.setTextSize(13);
            actionHint.setText(R.string.surround_manage);
            row.addView(actionHint);

            LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
            if (i > 0) lp.topMargin = gap;
            rosterList.addView(row, lp);
        }
    }

    private void onHostMapTap(int tappedRole) {
        SurroundService s = service;
        if (s == null) return;
        int[] ids = s.rosterIds();
        int[] roles = s.rosterRoles();
        String[] names = s.rosterNames();
        int n = Math.min(ids.length, Math.min(roles.length, names.length));
        for (int i = 0; i < n; i++) {
            if (roles[i] == tappedRole) {
                String speakerName = (names[i] == null || names[i].isEmpty()) ? "Speaker" : names[i];
                showSpeakerSheet(ids[i], roles[i], speakerName);
                return;
            }
        }
    }

    private void showSpeakerSheet(int peerId, int role, String speakerName) {
        Context ctx = getContext();
        if (ctx == null) return;
        dismissSpeakerSheet();
        BottomSheetDialog dialog = new BottomSheetDialog(ctx);
        View sheet = LayoutInflater.from(ctx).inflate(R.layout.surround_speaker_sheet, null);
        dialog.setContentView(sheet);

        View bottomSheet = dialog.findViewById(com.google.android.material.R.id.design_bottom_sheet);
        if (bottomSheet != null) {
            bottomSheet.setBackgroundColor(Color.TRANSPARENT);
        }

        float d = getResources().getDisplayMetrics().density;
        View sheetRoot = sheet.findViewById(R.id.surround_sheet_root);
        float radius = 24f * d;
        GradientDrawable topRounded = new GradientDrawable();
        topRounded.setColor(ContextCompat.getColor(ctx, R.color.ss_surface));
        topRounded.setCornerRadii(new float[]{radius, radius, radius, radius, 0, 0, 0, 0});
        sheetRoot.setBackground(topRounded);

        View handle = sheet.findViewById(R.id.surround_sheet_handle);
        GradientDrawable handleBg = new GradientDrawable();
        handleBg.setColor(ContextCompat.getColor(ctx, R.color.ss_hairline));
        handleBg.setCornerRadius(4f * d);
        handle.setBackground(handleBg);

        final int padB = sheetRoot.getPaddingBottom();
        ViewCompat.setOnApplyWindowInsetsListener(sheetRoot, (v, insets) -> {
            Insets sys = insets.getInsets(WindowInsetsCompat.Type.systemBars());
            v.setPadding(v.getPaddingLeft(), v.getPaddingTop(), v.getPaddingRight(), padB + sys.bottom);
            return insets;
        });

        TextView nameView = sheet.findViewById(R.id.surround_sheet_name);
        TextView roleView = sheet.findViewById(R.id.surround_sheet_role);
        TextView infoView = sheet.findViewById(R.id.surround_sheet_info);
        Button calBtn = sheet.findViewById(R.id.surround_sheet_calibrate);
        Button removeBtn = sheet.findViewById(R.id.surround_sheet_remove);

        int[] chipIds = {
                R.id.surround_sheet_chip_fl, R.id.surround_sheet_chip_fr,
                R.id.surround_sheet_chip_fc, R.id.surround_sheet_chip_lfe,
                R.id.surround_sheet_chip_sl, R.id.surround_sheet_chip_sr
        };
        int teal = ContextCompat.getColor(ctx, R.color.ss_accent_teal);
        int tealInk = ContextCompat.getColor(ctx, R.color.ss_accent_teal_ink);
        int bodyInk = ContextCompat.getColor(ctx, R.color.ss_text_body);
        for (int r = 0; r < chipIds.length; r++) {
            TextView chip = sheet.findViewById(chipIds[r]);
            if (chip == null) continue;
            if (r == role) {
                GradientDrawable activeBg = new GradientDrawable();
                activeBg.setColor(teal);
                activeBg.setCornerRadius(12f * d);
                chip.setBackground(activeBg);
                chip.setTextColor(tealInk);
            } else {
                chip.setBackgroundResource(R.drawable.ss_well_surface2);
                chip.setTextColor(bodyInk);
            }
        }

        nameView.setText(speakerName);
        roleView.setText(SurroundUi.speakerSheetRoleLabel(role));
        infoView.setText(buildSheetCalibrationNote(role));

        calBtn.setOnClickListener(v -> {
            dialog.dismiss();
            if (service != null) service.hostStartCalibration(peerId);
        });
        removeBtn.setOnClickListener(v -> {
            dialog.dismiss();
            if (service != null) showServiceResult(service.hostKick(peerId), false);
        });

        speakerSheet = dialog;
        dialog.show();
    }

    private String buildSheetCalibrationNote(int role) {
        SurroundService s = service;
        if (s != null) {
            String code = SurroundUi.roleCode(role);
            if (!code.isEmpty()) {
                for (String line : s.calibrationLines()) {
                    if (line.startsWith(code + ":") || line.startsWith(SurroundProtocol.roleName(role) + ":")) {
                        return "Last calibration: " + line;
                    }
                }
            }
            if (s.calibrationMessage() != null && !s.calibrationMessage().isEmpty()) {
                return s.calibrationMessage();
            }
        }
        return getString(R.string.surround_sheet_cal_default);
    }

    private void dismissSpeakerSheet() {
        if (speakerSheet != null && speakerSheet.isShowing()) {
            speakerSheet.dismiss();
        }
        speakerSheet = null;
    }

    private void showCalBanner(String text, int tone) {
        calBanner.show(text, null, tone);
    }

    private static boolean isPeerSessionState(int st) {
        return st == SurroundProtocol.STATE_CONNECTING
                || st == SurroundProtocol.STATE_AUTHENTICATING
                || st == SurroundProtocol.STATE_CONNECTED
                || st == SurroundProtocol.STATE_STREAMING
                || st == SurroundProtocol.STATE_CALIBRATING;
    }

    private static void setEnabledRecursive(View v, boolean enabled) {
        if (v == null) return;
        v.setEnabled(enabled);
        if (v instanceof ViewGroup) {
            ViewGroup g = (ViewGroup) v;
            for (int i = 0; i < g.getChildCount(); i++) setEnabledRecursive(g.getChildAt(i), enabled);
        }
    }

    // ------------------------------------------------------------------ local IP helper

    private static String getLocalIpAddress(Context ctx) {
        try {
            ConnectivityManager cm = ctx.getSystemService(ConnectivityManager.class);
            if (cm != null) {
                for (Network net : cm.getAllNetworks()) {
                    NetworkCapabilities caps = cm.getNetworkCapabilities(net);
                    if (caps == null) continue;
                    boolean isLan = caps.hasTransport(NetworkCapabilities.TRANSPORT_WIFI)
                            || caps.hasTransport(NetworkCapabilities.TRANSPORT_ETHERNET);
                    if (!isLan) continue;
                    LinkProperties lp = cm.getLinkProperties(net);
                    if (lp == null) continue;
                    for (LinkAddress la : lp.getLinkAddresses()) {
                        InetAddress a = la.getAddress();
                        if (a instanceof Inet4Address && !a.isLoopbackAddress() && !a.isLinkLocalAddress()) {
                            String h = a.getHostAddress();
                            if (h != null && !h.startsWith("192.0.0.")) return h;
                        }
                    }
                }
            }
        } catch (Exception ignored) {
        }

        String bestIp = "";
        int bestRank = Integer.MAX_VALUE;
        try {
            for (NetworkInterface ni : Collections.list(NetworkInterface.getNetworkInterfaces())) {
                if (!ni.isUp() || ni.isLoopback()) continue;
                String name = ni.getName() == null ? "" : ni.getName().toLowerCase(Locale.ROOT);
                boolean excluded = false;
                for (String p : EXCLUDED_IFACE_PREFIXES) {
                    if (name.startsWith(p)) {
                        excluded = true;
                        break;
                    }
                }
                if (excluded) continue;

                int group = PREFERRED_IFACE_PREFIXES.length;
                for (int i = 0; i < PREFERRED_IFACE_PREFIXES.length; i++) {
                    if (name.startsWith(PREFERRED_IFACE_PREFIXES[i])) {
                        group = i;
                        break;
                    }
                }
                for (InetAddress a : Collections.list(ni.getInetAddresses())) {
                    if (!(a instanceof Inet4Address) || a.isLoopbackAddress() || a.isLinkLocalAddress()) {
                        continue;
                    }
                    String h = a.getHostAddress();
                    if (h == null || h.startsWith("192.0.0.")) continue;
                    int sitePenalty = a.isSiteLocalAddress() ? 0 : 1;
                    int rank = group * 2 + sitePenalty;
                    if (rank < bestRank) {
                        bestRank = rank;
                        bestIp = h;
                    }
                }
            }
        } catch (Exception ignored) {
        }
        return bestIp;
    }
}
