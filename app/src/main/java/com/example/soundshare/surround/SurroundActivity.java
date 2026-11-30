package com.example.soundshare.surround;

import android.Manifest;
import android.content.ComponentName;
import android.content.pm.PackageManager;
import android.content.Intent;
import android.content.ServiceConnection;
import android.graphics.Typeface;
import android.text.SpannableString;
import android.text.Spanned;
import android.text.style.ForegroundColorSpan;
import android.net.Uri;
import android.os.Build;
import android.os.Bundle;
import android.os.Handler;
import android.os.IBinder;
import android.os.Looper;
import android.provider.Settings;
import android.view.View;
import android.view.ViewGroup;
import android.widget.ArrayAdapter;
import android.widget.Button;
import android.widget.CheckBox;
import android.widget.EditText;
import android.widget.LinearLayout;
import android.widget.RadioButton;
import android.widget.Spinner;
import android.widget.TextView;

import androidx.activity.result.ActivityResultLauncher;
import androidx.activity.result.contract.ActivityResultContracts;
import androidx.appcompat.app.AppCompatActivity;
import androidx.core.content.ContextCompat;

import com.example.soundshare.R;

import java.util.List;

/**
 * Standalone 5.1 Surround screen (SPEC §17): speaker mode (discovery on UDP 5013, 6-digit
 * pairing, position picker, calibration; nudge, device latency and raw telemetry under
 * "Advanced") and file-host mode (large pairing code, music picker, speaker list, Virtual 5.1;
 * name, network format, bass management and telemetry under "Advanced"). Everyday labels come
 * from {@link SurroundUi}; protocol names (FL, LFE, …) only appear in diagnostics.
 *
 * <p>The session lives in {@link SurroundService}; this activity only binds to it, so leaving or
 * swiping it away never stops playback (SPEC §14 "Lifecycle").
 */
public class SurroundActivity extends AppCompatActivity implements SurroundService.Listener {

    private static final long TELEMETRY_PERIOD_MS = 500;
    private static final int DISCOVERY_TIMEOUT_MS = 3000;
    private static final int[] HOST_MODES = {
            SurroundProtocol.MODE_PCM16, SurroundProtocol.MODE_PCM24,
            SurroundProtocol.MODE_FLAC16, SurroundProtocol.MODE_FLAC24};

    private final Handler main = new Handler(Looper.getMainLooper());
    private final long[] telemetry = new long[SurroundProtocol.TELEMETRY_SLOTS];

    private SurroundService service;
    private boolean bound;
    private SurroundDeviceCache cache;
    private String deviceKey;
    private boolean available;

    private TextView status, message, unavailable, roleText, nudgeValue, peerTelemetry,
            hostTelemetry, calStatus, hostCalStatus, hostCalResults, live;
    private SevenSegmentView pairingCode;
    private RoomMapView peerMap, hostMap;
    private View peerDisplay;
    private Button calibrate;
    private TextView hostStreamInfo;
    private SurroundMicCalibrator mic;
    private ActivityResultLauncher<String> micPermission;
    /** The capture in progress: cal id, local capture start and length (SPEC §13). */
    private int capturingCalId = 0;
    private long capturingStartNs = 0;
    private int capturingDurationMs = 0;
    private RadioButton modePeer, modeHost;
    private Button startStop, scan, connect, anyRole, nudgeMinus, nudgePlus, latencySave,
            rotateCode, pickFile, hostRestart;
    private EditText hostIp, code, latencyMs, hostName;
    private Spinner hostModeSpinner;
    private CheckBox bassMgmt, virtual51;
    private LinearLayout peerSection, hostSection, discoveredList, rosterList;

    private ActivityResultLauncher<String[]> pickAudio;
    private TextView peerDiagnosis, manualIp, peerAdvancedToggle, hostAdvancedToggle, hostHint,
            rosterTitle, bitperfectNote;
    private View peerAdvanced, hostAdvanced, pairingBlock;
    /** The "Advanced" folds (one state for both modes) and the manual host-address field. */
    private boolean advancedOpen, manualIpOpen;
    /**
     * A file picked while the service was unbound. The picker stops this activity (onStop
     * unbinds), and its result is delivered right after onStart, before the asynchronous rebind
     * has connected, so the pick is kept here and handled in onServiceConnected.
     */
    private Uri pendingPick;

    private final ServiceConnection conn = new ServiceConnection() {
        @Override public void onServiceConnected(ComponentName name, IBinder b) {
            service = ((SurroundService.LocalBinder) b).service();
            service.addListener(SurroundActivity.this);
            Uri pick = pendingPick;
            pendingPick = null;
            if (pick != null) onFilePicked(pick);
            refresh();
        }
        @Override public void onServiceDisconnected(ComponentName name) {
            if (service != null) service.removeListener(SurroundActivity.this);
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
        @Override public void onBindingDied(ComponentName name) {
            if (service != null) service.removeListener(SurroundActivity.this);
            service = null;
            if (bound) {
                try {
                    unbindService(this);
                } catch (IllegalArgumentException ignored) {
                }
                bound = false;
                main.post(() -> {
                    // Still between onStart and onStop (onStop clears `started`)?
                    if (started && !bound) bound = bindService(
                            new Intent(SurroundActivity.this, SurroundService.class), conn, 0);
                    refresh();
                });
            }
            refresh();
        }
    };
    /** True between onStart and onStop (the only time a binding should exist). */
    private boolean started;

    private final Runnable telemetryTick = new Runnable() {
        @Override public void run() {
            SurroundService s = service;
            if (s != null && s.hasEngine()
                    && s.getTelemetry(telemetry) == SurroundProtocol.OK) {
                boolean host = s.mode() == SurroundService.MODE_HOST;
                String text = SurroundProtocol.formatTelemetry(telemetry, host);
                if (!host) {
                    // Plain-language status stays visible; the raw numbers live under Advanced.
                    String why = s.peerDiagnosis(telemetry);
                    peerDiagnosis.setText(why);
                    peerDiagnosis.setVisibility(why.isEmpty() ? View.GONE : View.VISIBLE);
                    text = text + "\n" + SurroundUi.peerDiagnostics(telemetry);
                }
                (host ? hostTelemetry : peerTelemetry).setText(text);
            }
            if (s != null && s.hasEngine() && s.mode() == SurroundService.MODE_HOST) {
                hostStreamInfo.setText(s.hostStreamInfo()); // elapsed time
            }
            if (capturingCalId != 0) {
                calStatus.setText(SurroundCalibration.progress(System.nanoTime(),
                        capturingStartNs, capturingDurationMs));
            }
            main.postDelayed(this, TELEMETRY_PERIOD_MS);
        }
    };

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        setContentView(R.layout.surround_activity);
        cache = SurroundDeviceCache.forContext(this);
        deviceKey = SurroundDeviceCache.deviceKey(Build.MANUFACTURER, Build.MODEL);
        bindViews();
        pickAudio = registerForActivityResult(new ActivityResultContracts.OpenDocument(), this::onFilePicked);
        micPermission = registerForActivityResult(new ActivityResultContracts.RequestPermission(), granted -> {
            if (granted && service != null) show(service.requestCalibration());
            else if (!granted) calStatus.setText(R.string.surround_mic_denied);
        });
        mic = new SurroundMicCalibrator(this);

        available = NativeSurroundEngine.isAvailable();
        if (!available) {
            unavailable.setText(SurroundProtocol.NOT_AVAILABLE_MESSAGE);
            unavailable.setVisibility(View.VISIBLE);
            setEnabledRecursive(findViewById(android.R.id.content), false);
            return;
        }
        wireControls();
    }

    private void bindViews() {
        status = findViewById(R.id.surround_status);
        message = findViewById(R.id.surround_message);
        unavailable = findViewById(R.id.surround_unavailable);
        modePeer = findViewById(R.id.surround_mode_peer);
        modeHost = findViewById(R.id.surround_mode_host);
        startStop = findViewById(R.id.surround_start_stop);
        peerSection = findViewById(R.id.surround_peer_section);
        hostSection = findViewById(R.id.surround_host_section);
        scan = findViewById(R.id.surround_scan);
        discoveredList = findViewById(R.id.surround_discovered_list);
        hostIp = findViewById(R.id.surround_host_ip);
        code = findViewById(R.id.surround_code);
        connect = findViewById(R.id.surround_connect);
        roleText = findViewById(R.id.surround_role);
        anyRole = findViewById(R.id.surround_any_role);
        peerMap = findViewById(R.id.surround_peer_map);
        hostMap = findViewById(R.id.surround_host_map);
        peerDisplay = findViewById(R.id.surround_peer_display);
        live = findViewById(R.id.surround_live);
        nudgeMinus = findViewById(R.id.surround_nudge_minus);
        nudgePlus = findViewById(R.id.surround_nudge_plus);
        nudgeValue = findViewById(R.id.surround_nudge_value);
        latencyMs = findViewById(R.id.surround_latency_ms);
        latencySave = findViewById(R.id.surround_latency_save);
        peerTelemetry = findViewById(R.id.surround_telemetry);
        hostName = findViewById(R.id.surround_host_name);
        hostModeSpinner = findViewById(R.id.surround_host_mode);
        bassMgmt = findViewById(R.id.surround_bass_mgmt);
        virtual51 = findViewById(R.id.surround_virtual51);
        pairingCode = findViewById(R.id.surround_pairing_code);
        rotateCode = findViewById(R.id.surround_rotate_code);
        pickFile = findViewById(R.id.surround_pick_file);
        hostRestart = findViewById(R.id.surround_host_restart);
        rosterList = findViewById(R.id.surround_roster_list);
        hostTelemetry = findViewById(R.id.surround_host_telemetry);
        calibrate = findViewById(R.id.surround_calibrate);
        calStatus = findViewById(R.id.surround_cal_status);
        hostCalStatus = findViewById(R.id.surround_host_cal_status);
        hostCalResults = findViewById(R.id.surround_host_cal_results);
        hostStreamInfo = findViewById(R.id.surround_host_stream_info);
        peerDiagnosis = findViewById(R.id.surround_peer_diagnosis);
        manualIp = findViewById(R.id.surround_manual_ip);
        peerAdvancedToggle = findViewById(R.id.surround_peer_advanced_toggle);
        hostAdvancedToggle = findViewById(R.id.surround_host_advanced_toggle);
        peerAdvanced = findViewById(R.id.surround_peer_advanced);
        hostAdvanced = findViewById(R.id.surround_host_advanced);
        pairingBlock = findViewById(R.id.surround_pairing_block);
        hostHint = findViewById(R.id.surround_host_hint);
        rosterTitle = findViewById(R.id.surround_roster_title);
        bitperfectNote = findViewById(R.id.surround_bitperfect_note);
    }

    /** Readout colour: red on errors, bright amber while working, dim amber when idle. */
    private int statusColor(int state, int error) {
        if (error != SurroundProtocol.OK || state == SurroundProtocol.STATE_ERROR
                || state == SurroundProtocol.STATE_DISCONNECTED) return getColor(R.color.ss51_led_red);
        return getColor(state == SurroundProtocol.STATE_IDLE ? R.color.ss51_vfd_dim : R.color.ss51_vfd);
    }

    /** The Start / Stop label (the button colour carries the state). */
    private CharSequence powerLabel(String text, boolean on) {
        return text;
    }

    /** A quiet filled key or a small borderless key, for rows built in code. */
    private Button panelButton(boolean metal) {
        Button b = new Button(this);
        b.setStateListAnimator(null);
        Typeface legend = androidx.core.content.res.ResourcesCompat.getFont(this, R.font.figtree_semibold);
        if (legend != null) b.setTypeface(legend);
        b.setAllCaps(false);
        b.setLetterSpacing(0f);
        if (metal) {
            b.setBackgroundResource(R.drawable.ss51_metal_button);
            b.setTextColor(ContextCompat.getColorStateList(this, R.color.ss51_metal_text));
            b.setTextSize(14);
        } else {
            android.util.TypedValue tv = new android.util.TypedValue();
            getTheme().resolveAttribute(android.R.attr.selectableItemBackground, tv, true);
            b.setBackgroundResource(tv.resourceId);
            b.setTextColor(getColor(R.color.ss51_legend));
            b.setTextSize(14);
        }
        return b;
    }

    /** The phone's own name ("Galaxy S26 Ultra", or the one the user set), else the model. */
    private String deviceName() {
        try {
            String n = Settings.Global.getString(getContentResolver(), Settings.Global.DEVICE_NAME);
            if (n != null && !n.trim().isEmpty()) return n.trim();
        } catch (RuntimeException ignored) {
        }
        return Build.MODEL;
    }

    private void renderFolds() {
        peerAdvanced.setVisibility(advancedOpen ? View.VISIBLE : View.GONE);
        hostAdvanced.setVisibility(advancedOpen ? View.VISIBLE : View.GONE);
        bitperfectNote.setVisibility(advancedOpen ? View.VISIBLE : View.GONE);
        String label = SurroundUi.advancedLabel(advancedOpen);
        peerAdvancedToggle.setText(label);
        hostAdvancedToggle.setText(label);
        boolean showIp = manualIpOpen || hostIp.getText().length() > 0;
        hostIp.setVisibility(showIp ? View.VISIBLE : View.GONE);
        manualIp.setVisibility(showIp ? View.GONE : View.VISIBLE);
    }

    private void wireControls() {
        peerMap.setInteractive(false, null);
        hostMap.setInteractive(false, null);

        String[] modes = new String[HOST_MODES.length];
        for (int i = 0; i < modes.length; i++) modes[i] = SurroundProtocol.modeName(HOST_MODES[i]);
        // The spinner's own (themed) context: dark popup and readable items.
        ArrayAdapter<String> ma = new ArrayAdapter<>(hostModeSpinner.getContext(),
                android.R.layout.simple_spinner_item, modes);
        ma.setDropDownViewResource(android.R.layout.simple_spinner_dropdown_item);
        hostModeSpinner.setAdapter(ma);
        hostModeSpinner.setSelection(1); // PCM 24-bit
        hostName.setText(deviceName());
        View.OnClickListener fold = v -> {
            advancedOpen = !advancedOpen;
            renderFolds();
        };
        peerAdvancedToggle.setOnClickListener(fold);
        hostAdvancedToggle.setOnClickListener(fold);
        manualIp.setOnClickListener(v -> {
            manualIpOpen = true;
            renderFolds();
            hostIp.requestFocus();
        });
        renderFolds();

        modePeer.setOnCheckedChangeListener((b, c) -> refresh());
        modeHost.setOnCheckedChangeListener((b, c) -> refresh());
        startStop.setOnClickListener(v -> onStartStop());
        scan.setOnClickListener(v -> {
            if (service != null) show(service.startDiscovery(DISCOVERY_TIMEOUT_MS));
        });
        connect.setOnClickListener(v -> onConnect());
        anyRole.setOnClickListener(v -> requestPosition(SurroundProtocol.ROLE_ANY));
        nudgeMinus.setOnClickListener(v -> nudge(-1));
        nudgePlus.setOnClickListener(v -> nudge(+1));
        latencySave.setOnClickListener(v -> saveLatency());
        rotateCode.setOnClickListener(v -> {
            if (service != null) show(service.hostRotateCode());
        });
        pickFile.setOnClickListener(v -> pickAudio.launch(new String[]{"audio/*"}));
        calibrate.setOnClickListener(v -> onCalibrate());
        hostRestart.setOnClickListener(v -> {
            if (service != null) show(service.hostRestart());
        });
        int lat = cache.getDeviceLatencyUs(deviceKey);
        if (cache.hasDeviceLatency(deviceKey)) latencyMs.setText(String.valueOf(lat / 1000));
    }

    /** Asks the host for a position (a tapped cone, or any free one); remembered for reconnects. */
    private void requestPosition(int role) {
        if (service == null) return;
        cache.setPreferredRole(role);
        show(service.requestRole(role));
    }

    @Override
    protected void onStart() {
        super.onStart();
        started = true;
        if (!available) return;
        // Flag 0: bind only to a running service; the binding connects once it is started.
        // A binding that dies when the service stops is renewed in onBindingDied.
        bound = bindService(new Intent(this, SurroundService.class), conn, 0);
        main.post(telemetryTick);
        refresh();
    }

    @Override
    protected void onStop() {
        started = false;
        main.removeCallbacks(telemetryTick);
        abandonCapture();
        if (service != null) service.removeListener(this);
        if (bound) {
            try {
                unbindService(conn);
            } catch (IllegalArgumentException ignored) {
            }
            bound = false;
        }
        service = null;
        super.onStop();
    }

    @Override
    public void onSurroundUpdate() {
        refresh();
    }

    // ------------------------------------------------------------------ calibration (SPEC §13)

    private void onCalibrate() {
        if (service == null) return;
        if (ContextCompat.checkSelfPermission(this, Manifest.permission.RECORD_AUDIO)
                != PackageManager.PERMISSION_GRANTED) {
            micPermission.launch(Manifest.permission.RECORD_AUDIO);
            return;
        }
        calStatus.setText(R.string.surround_cal_hint);
        show(service.requestCalibration());
    }

    /** CAL_ARM for this phone: record now, while the activity is in the foreground. */
    @Override
    public boolean onCalibrationArm(int calId, long captureStartNs, int durationMs) {
        if (ContextCompat.checkSelfPermission(this, Manifest.permission.RECORD_AUDIO)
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

    /** Leaving the screen mid-capture loses the microphone: report the failure right away. */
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

    private void onStartStop() {
        SurroundService s = service;
        int phase = phase();
        if (phase == SurroundUi.PHASE_STOPPING) return; // already stopping (idempotent)
        if (SurroundUi.buttonStops(phase)) {
            abandonCapture();
            // Bound: stop directly (no service start needed); otherwise via an intent.
            if (s != null) s.stopSession();
            else SurroundService.stop(this);
            refresh();
            return;
        }
        int rc;
        if (modeHost.isChecked()) {
            int pos = Math.max(0, hostModeSpinner.getSelectedItemPosition());
            String name = hostName.getText().toString().trim();
            rc = SurroundService.start(this, SurroundService.MODE_HOST,
                    name.isEmpty() ? deviceName() : name, HOST_MODES[Math.min(pos, HOST_MODES.length - 1)],
                    SurroundProtocol.hostFlags(bassMgmt.isChecked(), virtual51.isChecked()));
        } else {
            rc = SurroundService.start(this, SurroundService.MODE_PEER, deviceName(), 0, 0);
        }
        show(rc);
        if (rc == SurroundProtocol.OK && !bound) {
            bound = bindService(new Intent(this, SurroundService.class), conn, 0);
        }
        refresh();
    }

    private void onConnect() {
        SurroundService s = service;
        if (s == null) return;
        int st = s.state();
        boolean busy = st == SurroundProtocol.STATE_CONNECTING || st == SurroundProtocol.STATE_AUTHENTICATING
                || st == SurroundProtocol.STATE_CONNECTED || st == SurroundProtocol.STATE_STREAMING
                || st == SurroundProtocol.STATE_CALIBRATING;
        if (busy) {
            show(s.disconnect());
            return;
        }
        String ip = hostIp.getText().toString().trim();
        String c = code.getText().toString().trim();
        if (!SurroundProtocol.isValidIpv4(ip)) {
            hostIp.setError("Enter the host's IPv4 address");
            return;
        }
        if (!SurroundProtocol.isValidCode6(c)) {
            code.setError("Enter the 6 digits shown on the host");
            return;
        }
        show(s.connect(ip, c));
    }

    /** ±1 ms nudge; refused (with the exact D23 message) if role offset + nudge > 100 ms. */
    private void nudge(int dir) {
        int prev = cache.getNudgeUs(deviceKey);
        int next = SurroundProtocol.nudgeStep(prev, dir);
        SurroundService s = service;
        int role = s != null ? s.roleOffsetUs() : 0;
        if (!SurroundProtocol.offsetsFit(role, next)) {
            message.setText(SurroundProtocol.OFFSET_LIMIT_MESSAGE);
            return;
        }
        cache.setNudgeUs(deviceKey, next);
        if (s != null && s.hasEngine() && s.mode() == SurroundService.MODE_PEER) {
            int rc = s.setOffsets(next, cache.getDeviceLatencyUs(deviceKey));
            if (rc == SurroundProtocol.ERR_INVALID_ARG) {
                // Native refused (D23): keep the previous nudge.
                cache.setNudgeUs(deviceKey, prev);
                message.setText(SurroundProtocol.OFFSET_LIMIT_MESSAGE);
            } else {
                show(rc);
            }
        }
        nudgeValue.setText(SurroundProtocol.formatOffsetMs(cache.getNudgeUs(deviceKey)));
    }

    private void saveLatency() {
        String t = latencyMs.getText().toString().trim();
        long ms;
        try {
            ms = t.isEmpty() ? 0 : Long.parseLong(t);
        } catch (NumberFormatException e) {
            latencyMs.setError("0–200");
            return;
        }
        int us = cache.setDeviceLatencyUs(deviceKey, ms * 1000L);
        latencyMs.setText(String.valueOf(us / 1000));
        applyOffsets();
    }

    private void applyOffsets() {
        SurroundService s = service;
        if (s != null && s.hasEngine() && s.mode() == SurroundService.MODE_PEER) {
            show(s.setOffsets(cache.getNudgeUs(deviceKey), cache.getDeviceLatencyUs(deviceKey)));
        }
    }

    private void onFilePicked(Uri uri) {
        if (uri == null) return;
        SurroundService s = service;
        if (s == null) {
            pendingPick = uri; // the rebind after the picker hasn't connected yet
            return;
        }
        String mime = null, name = null;
        try {
            mime = getContentResolver().getType(uri);
            try (android.database.Cursor c = getContentResolver().query(uri,
                    new String[]{android.provider.OpenableColumns.DISPLAY_NAME}, null, null, null)) {
                if (c != null && c.moveToFirst()) name = c.getString(0);
            }
        } catch (RuntimeException ignored) {
        }
        String problem = SurroundUi.sourceProblem(mime, name);
        if (problem != null) {
            s.setSourceMessage(problem); // refused before native: say why, list the formats
            return;
        }
        show(s.hostSetSourceFile(uri, name));
    }

    private void show(int rc) {
        if (rc != SurroundProtocol.OK) message.setText(SurroundProtocol.errorMessage(rc));
    }

    // ------------------------------------------------------------------ rendering

    private void refresh() {
        if (!available) return;
        SurroundService s = service;
        boolean running = s != null && s.hasEngine();
        int phase = phase();
        boolean active = phase != SurroundUi.PHASE_IDLE;
        boolean hostUi = running ? s.mode() == SurroundService.MODE_HOST : modeHost.isChecked();
        if (running) {
            modeHost.setChecked(hostUi);
            modePeer.setChecked(!hostUi);
        }
        modePeer.setEnabled(SurroundUi.modeSelectable(phase));
        modeHost.setEnabled(SurroundUi.modeSelectable(phase));
        boolean stops = SurroundUi.buttonStops(phase) || phase == SurroundUi.PHASE_STOPPING;
        startStop.setText(powerLabel(SurroundUi.startStopLabel(phase), stops));
        // Start is the primary action; Stop is quiet with the alert colour in its text.
        startStop.setBackgroundResource(stops ? R.drawable.bg_button_red : R.drawable.bg_button_green);
        startStop.setTextColor(getColor(stops ? R.color.ss_alert_text : R.color.ss_on_action));
        startStop.setEnabled(SurroundUi.startStopEnabled(phase));
        peerDisplay.setVisibility(hostUi ? View.GONE : View.VISIBLE);
        peerSection.setVisibility(hostUi ? View.GONE : View.VISIBLE);
        hostSection.setVisibility(hostUi ? View.VISIBLE : View.GONE);
        nudgeValue.setText(SurroundProtocol.formatOffsetMs(cache.getNudgeUs(deviceKey)));

        if (s == null || !running) {
            // Not hosting/playing: one hint at the top, nothing stale below.
            message.setText(active ? "" : SurroundUi.idleHint(hostUi));
            status.setText(SurroundUi.readout(active ? "Starting" : SurroundUi.statusTitle(SurroundProtocol.STATE_IDLE)));
            status.setTextColor(getColor(active ? R.color.ss51_vfd : R.color.ss51_vfd_dim));
            live.setTextColor(getColor(R.color.ss51_legend_muted));
            peerMap.setSelf(-1);
            peerMap.setActive(false);
            peerMap.setInteractive(false, null);
            hostMap.setNames(null);
            hostMap.setActive(false);
            setPeerControls(false, SurroundProtocol.STATE_IDLE);
            setHostControls(false);
            pairingBlock.setVisibility(View.GONE);
            hostStreamInfo.setVisibility(View.GONE);
            hostHint.setVisibility(View.GONE);
            roleText.setText(SurroundUi.readout(SurroundUi.channelReadout(SurroundProtocol.ROLE_STANDBY)));
            peerDiagnosis.setVisibility(View.GONE);
            if (s == null) return;
        }
        int st = s.state();
        if (running) {
            status.setText(SurroundUi.readout(SurroundUi.statusTitle(st)));
            status.setTextColor(statusColor(st, s.lastError()));
            // The service's message is often just the state name again: show it only if it adds
            // something (an error, "X joined.", calibration news).
            String m = s.message();
            message.setText(m.equals(SurroundProtocol.stateName(st)) ? "" : m);
        } else if (s.lastError() != SurroundProtocol.OK && !s.message().isEmpty()) {
            message.setText(s.message()); // e.g. a failed start: never hide the reason
        }
        if (hostUi) {
            setHostControls(running);
            String c = s.pairingCode();
            boolean showCode = running && c != null && !c.isEmpty();
            pairingBlock.setVisibility(showCode ? View.VISIBLE : View.GONE);
            pairingCode.setText(showCode ? c : "");
            boolean fault = st == SurroundProtocol.STATE_HOST_LISTENING
                    && s.lastError() == SurroundProtocol.ERR_AUDIO_DEVICE;
            if (fault) message.setText(SurroundProtocol.CLOCK_FAULT_MESSAGE);
            hostRestart.setVisibility(fault ? View.VISIBLE : View.GONE);
            hostStreamInfo.setVisibility(running ? View.VISIBLE : View.GONE);
            if (running) hostStreamInfo.setText(s.hostStreamInfo());
            boolean streaming = st == SurroundProtocol.STATE_HOST_STREAMING
                    || st == SurroundProtocol.STATE_HOST_CALIBRATING;
            live.setTextColor(getColor(running && streaming ? R.color.ss51_led_red : R.color.ss51_legend_muted));
            hostMap.setNames(running ? SurroundUi.namesByRole(s.rosterRoles(), s.rosterNames()) : null);
            hostMap.setActive(running && streaming);
            boolean upmix = (s.hostFlags() & SurroundProtocol.HOST_FLAG_UPMIX) != 0;
            String hint = running ? SurroundUi.silentRoleHint(streaming, upmix, s.rosterRoles()) : "";
            hostHint.setText(hint);
            hostHint.setVisibility(hint.isEmpty() ? View.GONE : View.VISIBLE);
            hostCalStatus.setText(s.calibrationMessage());
            StringBuilder lines = new StringBuilder();
            for (String l : s.calibrationLines()) lines.append(l).append('\n');
            hostCalResults.setText(lines.toString().trim());
            renderRoster(s);
        } else {
            setPeerControls(running, st);
            boolean playing = st == SurroundProtocol.STATE_STREAMING || st == SurroundProtocol.STATE_CALIBRATING;
            live.setTextColor(getColor(running && playing ? R.color.ss51_led_red : R.color.ss51_legend_muted));
            if (running) roleText.setText(SurroundUi.readout(SurroundUi.channelReadout(s.role())));
            peerMap.setSelf(running ? s.role() : -1);
            peerMap.setActive(running && playing);
            renderDiscovered(s.discovered());
            if (capturingCalId == 0) calStatus.setText(s.calibrationMessage());
        }
    }

    private void setPeerControls(boolean running, int st) {
        boolean session = st == SurroundProtocol.STATE_CONNECTING || st == SurroundProtocol.STATE_AUTHENTICATING
                || st == SurroundProtocol.STATE_CONNECTED || st == SurroundProtocol.STATE_STREAMING
                || st == SurroundProtocol.STATE_CALIBRATING;
        boolean authed = st == SurroundProtocol.STATE_CONNECTED || st == SurroundProtocol.STATE_STREAMING;
        scan.setEnabled(running && !session);
        hostIp.setEnabled(running && !session);
        code.setEnabled(running && !session);
        connect.setEnabled(running);
        connect.setText(session ? R.string.surround_disconnect : R.string.surround_connect);
        anyRole.setEnabled(authed);
        peerMap.setInteractive(authed, authed ? this::requestPosition : null);
        calibrate.setEnabled(authed && capturingCalId == 0);
    }

    private void setHostControls(boolean running) {
        hostName.setEnabled(!running);
        hostModeSpinner.setEnabled(!running);
        bassMgmt.setEnabled(!running);
        virtual51.setEnabled(!running);
        rotateCode.setEnabled(running);
        pickFile.setEnabled(running);
        pickFile.setVisibility(running ? View.VISIBLE : View.GONE);
    }

    private void renderDiscovered(List<SurroundProtocol.DiscoveredHost> hosts) {
        discoveredList.removeAllViews();
        for (SurroundProtocol.DiscoveredHost h : hosts) {
            Button b = panelButton(true);
            b.setText(h.label());
            b.setEnabled(h.isCompatible());
            b.setOnClickListener(v -> {
                hostIp.setText(h.replyIp);
                renderFolds(); // shows which host was picked
                code.requestFocus();
            });
            LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
            lp.topMargin = (int) (8 * getResources().getDisplayMetrics().density);
            discoveredList.addView(b, lp);
        }
    }

    private void renderRoster(SurroundService s) {
        rosterList.removeAllViews();
        int[] ids = s.rosterIds();
        int[] roles = s.rosterRoles();
        String[] names = s.rosterNames();
        int n = Math.min(ids.length, Math.min(roles.length, names.length));
        rosterTitle.setVisibility(n > 0 ? View.VISIBLE : View.GONE);
        for (int i = 0; i < n; i++) {
            final int id = ids[i];
            LinearLayout row = new LinearLayout(this);
            row.setOrientation(LinearLayout.HORIZONTAL);
            row.setGravity(android.view.Gravity.CENTER_VERTICAL);
            LinearLayout who = new LinearLayout(this);
            who.setOrientation(LinearLayout.VERTICAL);
            TextView name = new TextView(this);
            name.setTextColor(getColor(R.color.ss51_legend));
            name.setTextSize(16);
            name.setText(names[i]);
            TextView pos = new TextView(this);
            boolean hasRole = roles[i] != SurroundProtocol.ROLE_STANDBY;
            pos.setTextColor(getColor(hasRole ? R.color.ss51_legend_muted : R.color.ss51_vfd_warn));
            pos.setTextSize(14);
            pos.setText(SurroundUi.roleLabel(roles[i]));
            who.addView(name);
            who.addView(pos);
            row.setPadding(0, 8, 0, 8);
            row.addView(who, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));
            Button kick = panelButton(false);
            kick.setTextColor(getColor(R.color.ss51_led_red));
            kick.setText(R.string.surround_kick);
            kick.setOnClickListener(v -> {
                if (service != null) show(service.hostKick(id));
            });
            row.addView(kick);
            Button cal = panelButton(false);
            cal.setText(R.string.surround_calibrate_with);
            cal.setOnClickListener(v -> {
                if (service != null) service.hostStartCalibration(id); // shows its own message
            });
            row.addView(cal);
            rosterList.addView(row);
        }
    }

    private static void setEnabledRecursive(View v, boolean enabled) {
        if (v == null) return;
        v.setEnabled(enabled);
        if (v instanceof ViewGroup) {
            ViewGroup g = (ViewGroup) v;
            for (int i = 0; i < g.getChildCount(); i++) setEnabledRecursive(g.getChildAt(i), enabled);
        }
    }
}
