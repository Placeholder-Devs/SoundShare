package com.example.soundshare.surround;

import android.Manifest;
import android.annotation.SuppressLint;
import android.content.Context;
import android.content.pm.PackageManager;
import android.media.AudioFormat;
import android.media.AudioManager;
import android.media.AudioRecord;
import android.media.AudioTimestamp;
import android.util.Log;

import androidx.core.content.ContextCompat;

/**
 * Phase 3 microphone capture (SPEC §13): ONE {@link AudioRecord} (UNPROCESSED when supported,
 * else VOICE_RECOGNITION; 48 kHz mono PCM16), opened ≥ 500 ms before capture_start and read
 * continuously into ONE pre-sized buffer until capture_start + capture_ms + 100 ms. The mic is
 * never stopped, paused or reopened between chirps. The time of pcm[0] comes from
 * {@code AudioRecord.getTimestamp(TIMEBASE_MONOTONIC)}.
 *
 * <p>Runs on its own thread; the activity must be in the foreground (mic is while-in-use only).
 */
public final class SurroundMicCalibrator {
    private static final String TAG = "SoundShare51";

    /** Delivered on the capture thread. {@code firstSampleNs == 0} means the capture failed. */
    public interface Done {
        void onCaptured(int calId, short[] pcm, long firstSampleNs);
    }

    private final Context context;
    private volatile boolean cancelled;
    private Thread thread;

    public SurroundMicCalibrator(Context context) {
        this.context = context.getApplicationContext();
    }

    /** Starts the capture for one CAL_ARM (times are local CLOCK_MONOTONIC). */
    public void start(int calId, long captureStartNs, int durationMs, Done done) {
        cancel();
        cancelled = false;
        thread = new Thread(() -> run(calId, captureStartNs, durationMs, done), "ss51-mic");
        thread.start();
    }

    public void cancel() {
        cancelled = true;
        Thread t = thread;
        thread = null;
        if (t != null) t.interrupt();
    }

    private int audioSource() {
        String prop = null;
        try {
            AudioManager am = (AudioManager) context.getSystemService(Context.AUDIO_SERVICE);
            if (am != null) prop = am.getProperty(AudioManager.PROPERTY_SUPPORT_AUDIO_SOURCE_UNPROCESSED);
        } catch (RuntimeException ignored) {
        }
        return SurroundCalibration.chooseAudioSource(prop);
    }

    @SuppressLint("MissingPermission") // checked just below
    private void run(int calId, long captureStartNs, int durationMs, Done done) {
        short[] pcm = new short[0];
        long firstNs = 0;
        AudioRecord rec = null;
        try {
            if (ContextCompat.checkSelfPermission(context, Manifest.permission.RECORD_AUDIO)
                    != PackageManager.PERMISSION_GRANTED) {
                return;
            }
            // System.nanoTime() is CLOCK_MONOTONIC on Android, the clock of the CAL_ARM times.
            SurroundCalibration.Plan plan = SurroundCalibration.plan(System.nanoTime(),
                    captureStartNs, durationMs);
            if (plan == null) return;
            pcm = new short[plan.samples]; // the ONE buffer for the whole capture
            int min = AudioRecord.getMinBufferSize(SurroundCalibration.SAMPLE_RATE,
                    AudioFormat.CHANNEL_IN_MONO, AudioFormat.ENCODING_PCM_16BIT);
            int bufBytes = Math.max(min, SurroundCalibration.SAMPLE_RATE / 5 * 2) * 2;
            rec = new AudioRecord(audioSource(), SurroundCalibration.SAMPLE_RATE,
                    AudioFormat.CHANNEL_IN_MONO, AudioFormat.ENCODING_PCM_16BIT, bufBytes);
            if (rec.getState() != AudioRecord.STATE_INITIALIZED) return;
            long wait = plan.startAtNs - System.nanoTime();
            if (wait > 0) Thread.sleep(wait / 1_000_000L, (int) (wait % 1_000_000L));
            if (cancelled) return;
            rec.startRecording();
            AudioTimestamp ts = new AudioTimestamp();
            int read = 0;
            long tsNano = 0, tsFrame = 0;
            boolean haveTs = false;
            while (read < pcm.length && !cancelled) {
                int n = rec.read(pcm, read, Math.min(960, pcm.length - read), AudioRecord.READ_BLOCKING);
                if (n < 0) return;
                read += n;
                // pcm[0] is the first frame ever read, so framesReadBeforePcm0 = 0.
                if (rec.getTimestamp(ts, AudioTimestamp.TIMEBASE_MONOTONIC) == AudioRecord.SUCCESS) {
                    tsNano = ts.nanoTime;
                    tsFrame = ts.framePosition;
                    haveTs = true;
                }
            }
            if (cancelled || read < pcm.length || !haveTs) return;
            long first = SurroundCalibration.firstSampleNs(tsNano, tsFrame, 0);
            if (SurroundCalibration.covers(first, pcm.length, captureStartNs, durationMs)) firstNs = first;
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
        } catch (RuntimeException e) {
            Log.w(TAG, "calibration capture failed: " + e.getMessage());
        } finally {
            if (rec != null) {
                try {
                    rec.stop();
                } catch (RuntimeException ignored) {
                }
                rec.release();
            }
            if (!cancelled) done.onCaptured(calId, pcm, firstNs);
        }
    }
}
