package com.example.soundshare.devenv.experiments.hrtf.playback

import android.content.Context
import android.media.AudioAttributes
import android.media.AudioDeviceInfo
import android.media.AudioFormat
import android.media.AudioManager
import android.media.AudioTimestamp
import android.media.AudioTrack
import android.os.Process
import com.example.soundshare.devenv.experiments.hrtf.BinauralParams
import com.example.soundshare.devenv.experiments.hrtf.BinauralProcessor
import com.example.soundshare.devenv.experiments.hrtf.BinauralTelemetry
import com.example.soundshare.devenv.experiments.hrtf.HrirPack
import com.example.soundshare.devenv.experiments.hrtf.MultichannelAudioSource
import com.example.soundshare.devenv.experiments.hrtf.ObjectTrackingSource
import com.example.soundshare.devenv.experiments.hrtf.PlaybackPosition
import com.example.soundshare.devenv.experiments.hrtf.SpatialPoint
import com.example.soundshare.devenv.experiments.hrtf.Speaker71
import com.example.soundshare.devenv.experiments.hrtf.Surround51Mapping
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicLong
import java.util.concurrent.atomic.AtomicReference
import kotlin.math.abs
import kotlin.math.log10
import kotlin.math.sqrt

/**
 * Dedicated low-latency real-time audio output player driving a [BinauralProcessor] from a
 * [MultichannelAudioSource] in 256-frame interleaved float32 blocks at 48,000 Hz.
 *
 * Supports true [pause] / [resume] / [togglePause], [seekToMs] (flushing `AudioTrack` and calling
 * `processor.resetState()` cleanly on the audio thread), [setLooping], dynamic
 * [setSurround51Mapping], and live [playbackPosition] / [telemetry] StateFlows.
 */
class HrirAudioPlayer(
    private val processor: BinauralProcessor,
    initialSource: MultichannelAudioSource,
    initialParams: BinauralParams = BinauralParams(),
    initialPack: HrirPack? = null,
) {
    private data class PendingSourceSwap(
        val source: MultichannelAudioSource,
        val closePrevious: Boolean,
    )

    private val _telemetry = MutableStateFlow(BinauralTelemetry())
    val telemetry: StateFlow<BinauralTelemetry> = _telemetry.asStateFlow()

    private val _isPlaying = MutableStateFlow(false)
    val isPlaying: StateFlow<Boolean> = _isPlaying.asStateFlow()

    private val _playbackPosition = MutableStateFlow(
        PlaybackPosition(
            positionMs = initialSource.positionMs,
            durationMs = initialSource.durationMs,
            isPaused = false,
            isLooping = true,
        ),
    )
    val playbackPosition: StateFlow<PlaybackPosition> = _playbackPosition.asStateFlow()

    @Volatile
    private var activeSource: MultichannelAudioSource = initialSource

    @Volatile
    private var isLooping: Boolean = true

    @Volatile
    private var currentSurround51Mapping: Surround51Mapping = initialParams.surround51Mapping

    private val pendingSource = AtomicReference<PendingSourceSwap?>(null)
    private val pendingParams = AtomicReference<BinauralParams?>(initialParams)
    private val pendingPack = AtomicReference<HrirPack?>(initialPack)
    private val pendingPing = AtomicReference<Speaker71?>(null)
    private val pendingSeekMs = AtomicLong(-1L)
    private val pendingSurround51Mapping = AtomicReference<Surround51Mapping?>(null)

    private val running = AtomicBoolean(false)
    private val paused = AtomicBoolean(false)
    private val released = AtomicBoolean(false)
    private val pauseWakeLock = Object()
    private var audioThread: Thread? = null

    init {
        processor.setParams(initialParams)
        initialSource.setSurround51Mapping(initialParams.surround51Mapping)
        initialSource.setLooping(isLooping)
        if (initialPack != null) {
            processor.setPack(initialPack)
        }
    }

    fun setSource(source: MultichannelAudioSource, closePrevious: Boolean = false) {
        if (released.get()) return
        source.setSurround51Mapping(currentSurround51Mapping)
        source.setLooping(isLooping)
        if (running.get()) {
            val displaced = pendingSource.getAndSet(PendingSourceSwap(source, closePrevious))
            if (displaced != null && displaced.closePrevious && displaced.source !== source) {
                runCatching { displaced.source.close() }
            }
            synchronized(pauseWakeLock) {
                pauseWakeLock.notifyAll()
            }
        } else {
            val prev = activeSource
            activeSource = source
            processor.resetState()
            if (closePrevious && prev !== source) {
                runCatching { prev.close() }
            }
            publishPlaybackPosition()
        }
    }

    fun setParams(params: BinauralParams) {
        currentSurround51Mapping = params.surround51Mapping
        pendingParams.set(params)
        pendingSurround51Mapping.set(params.surround51Mapping)
        if (!running.get()) {
            activeSource.setSurround51Mapping(params.surround51Mapping)
        }
        synchronized(pauseWakeLock) {
            pauseWakeLock.notifyAll()
        }
    }

    fun setPack(pack: HrirPack) {
        pendingPack.set(pack)
        synchronized(pauseWakeLock) {
            pauseWakeLock.notifyAll()
        }
    }

    fun triggerSpeakerPing(speaker: Speaker71) {
        pendingPing.set(speaker)
    }

    fun setSurround51Mapping(mapping: Surround51Mapping) {
        currentSurround51Mapping = mapping
        pendingSurround51Mapping.set(mapping)
        activeSource.setSurround51Mapping(mapping)
        synchronized(pauseWakeLock) {
            pauseWakeLock.notifyAll()
        }
    }

    fun setLooping(loop: Boolean) {
        isLooping = loop
        activeSource.setLooping(loop)
        publishPlaybackPosition()
    }

    fun seekToMs(positionMs: Long) {
        if (released.get()) return
        val clamped = positionMs.coerceAtLeast(0L)
        if (!running.get()) {
            activeSource.seekToMs(clamped)
            processor.resetState()
            publishPlaybackPosition()
            return
        }
        pendingSeekMs.set(clamped)
        _playbackPosition.value = _playbackPosition.value.copy(
            positionMs = clamped.coerceIn(0L, activeSource.durationMs.coerceAtLeast(clamped)),
        )
        synchronized(pauseWakeLock) {
            pauseWakeLock.notifyAll()
        }
    }

    @Synchronized
    fun start() {
        if (released.get()) return
        if (running.get()) {
            if (paused.get()) resume()
            return
        }
        paused.set(false)
        running.set(true)
        _isPlaying.value = true
        publishPlaybackPosition()
        audioThread = Thread(::runAudioLoop, "hrtf-audio-player").apply {
            start()
        }
    }

    @Synchronized
    fun pause() {
        if (!running.get() || paused.get()) return
        paused.set(true)
        _isPlaying.value = false
        publishPlaybackPosition()
        synchronized(pauseWakeLock) {
            pauseWakeLock.notifyAll()
        }
    }

    @Synchronized
    fun resume() {
        if (released.get()) return
        if (!running.get()) {
            start()
            return
        }
        if (paused.getAndSet(false)) {
            _isPlaying.value = true
            publishPlaybackPosition()
            synchronized(pauseWakeLock) {
                pauseWakeLock.notifyAll()
            }
        }
    }

    @Synchronized
    fun togglePause() {
        when {
            !running.get() -> start()
            paused.get() -> resume()
            else -> pause()
        }
    }

    @Synchronized
    fun stop() {
        paused.set(false)
        if (!running.getAndSet(false)) {
            _isPlaying.value = false
            publishPlaybackPosition()
            return
        }
        synchronized(pauseWakeLock) {
            pauseWakeLock.notifyAll()
        }
        val thread = audioThread
        audioThread = null
        if (thread != null && Thread.currentThread() !== thread) {
            runCatching { thread.join(1000) }
        }
        _isPlaying.value = false
        _telemetry.value = BinauralTelemetry()
        publishPlaybackPosition()
    }

    @Synchronized
    fun release(closeCurrentSource: Boolean = false) {
        if (released.getAndSet(true)) return
        stop()
        pendingSource.getAndSet(null)?.let { pending ->
            if (pending.closePrevious) runCatching { pending.source.close() }
        }
        pendingPack.set(null)
        pendingParams.set(null)
        pendingPing.set(null)
        pendingSurround51Mapping.set(null)
        pendingSeekMs.set(-1L)
        if (closeCurrentSource) {
            runCatching { activeSource.close() }
        }
    }

    private fun runAudioLoop() {
        Process.setThreadPriority(Process.THREAD_PRIORITY_URGENT_AUDIO)

        val sampleRate = processor.sampleRate
        val blockSize = processor.blockSize
        val blockBudgetMicros = (blockSize * 1_000_000L) / sampleRate.coerceAtLeast(1)

        val inputs = Array(NUM_71_CHANNELS) { FloatArray(blockSize) }
        val outLeft = FloatArray(blockSize)
        val outRight = FloatArray(blockSize)
        val interleaved = FloatArray(blockSize * 2)

        var track: AudioTrack? = null
        try {
            val minBytes = AudioTrack.getMinBufferSize(
                sampleRate,
                AudioFormat.CHANNEL_OUT_STEREO,
                AudioFormat.ENCODING_PCM_FLOAT,
            ).coerceAtLeast(blockSize * 2 * Float.SIZE_BYTES)

            val bufferBytes = maxOf(minBytes, blockSize * 2 * Float.SIZE_BYTES * 6)
            track = AudioTrack.Builder()
                .setAudioAttributes(
                    AudioAttributes.Builder()
                        .setUsage(AudioAttributes.USAGE_MEDIA)
                        .setContentType(AudioAttributes.CONTENT_TYPE_MUSIC)
                        .build(),
                )
                .setAudioFormat(
                    AudioFormat.Builder()
                        .setSampleRate(sampleRate)
                        .setChannelMask(AudioFormat.CHANNEL_OUT_STEREO)
                        .setEncoding(AudioFormat.ENCODING_PCM_FLOAT)
                        .build(),
                )
                .setTransferMode(AudioTrack.MODE_STREAM)
                .setPerformanceMode(AudioTrack.PERFORMANCE_MODE_LOW_LATENCY)
                .setBufferSizeInBytes(bufferBytes)
                .build()

            val audioTimestamp = AudioTimestamp()
            var framesWrittenToTrack = 0L

            processor.reset()
            applyPendingUpdates(track, onTrackFlushed = { framesWrittenToTrack = 0L })
            if (!paused.get()) {
                track.play()
            }

            var blocksInWindow = 0
            var sumLeftSq = 0.0
            var sumRightSq = 0.0
            var maxPeak = 0f
            var maxComputeMicros = 0L
            var anyLimiter = false
            var orSpeakerMask = 0
            val windowChannelRmsDb = FloatArray(NUM_71_CHANNELS) { -96f }
            var lastTrackedObject = SpatialPoint()

            while (running.get()) {
                val sourceSwapped = applyPendingUpdates(track, onTrackFlushed = { framesWrittenToTrack = 0L })
                if (sourceSwapped) {
                    blocksInWindow = 0
                    sumLeftSq = 0.0
                    sumRightSq = 0.0
                    maxPeak = 0f
                    maxComputeMicros = 0L
                    anyLimiter = false
                    orSpeakerMask = 0
                    windowChannelRmsDb.fill(-96f)
                    lastTrackedObject = SpatialPoint()
                }

                if (paused.get()) {
                    if (track.playState == AudioTrack.PLAYSTATE_PLAYING) {
                        runCatching {
                            track.pause()
                            track.flush()
                        }
                        framesWrittenToTrack = 0L
                    }
                    synchronized(pauseWakeLock) {
                        if (running.get() &&
                            paused.get() &&
                            pendingSeekMs.get() < 0L &&
                            pendingSource.get() == null &&
                            pendingParams.get() == null &&
                            pendingPack.get() == null
                        ) {
                            runCatching { pauseWakeLock.wait(20) }
                        }
                    }
                    continue
                }

                if (track.playState != AudioTrack.PLAYSTATE_PLAYING) {
                    runCatching { track.play() }
                }

                val source = activeSource
                val sourceMask = source.readBlock(inputs, blockSize)
                val blockTelemetry = processor.processBlock(
                    inputs = inputs,
                    inputChannels = source.channelCount,
                    outLeft = outLeft,
                    outRight = outRight,
                    frameCount = blockSize,
                    activeSpeakerMask = sourceMask,
                )

                var blockPeak = 0f
                for (i in 0 until blockSize) {
                    val l = sanitizeSample(outLeft[i])
                    val r = sanitizeSample(outRight[i])
                    interleaved[2 * i] = l
                    interleaved[2 * i + 1] = r
                    sumLeftSq += (l * l).toDouble()
                    sumRightSq += (r * r).toDouble()
                    val absL = abs(l)
                    val absR = abs(r)
                    if (absL > blockPeak) blockPeak = absL
                    if (absR > blockPeak) blockPeak = absR
                }
                if (blockPeak > maxPeak) maxPeak = blockPeak
                if (blockTelemetry.blockComputeMicros > maxComputeMicros) {
                    maxComputeMicros = blockTelemetry.blockComputeMicros
                }
                if (blockTelemetry.limiterActive) anyLimiter = true
                orSpeakerMask = orSpeakerMask or (blockTelemetry.activeSpeakerMask or sourceMask)
                val blockChRms = blockTelemetry.channelRmsDb
                val chCount = minOf(NUM_71_CHANNELS, blockChRms.size)
                if (blocksInWindow == 0) {
                    for (ch in 0 until chCount) {
                        windowChannelRmsDb[ch] = blockChRms[ch]
                    }
                } else {
                    for (ch in 0 until chCount) {
                        if (blockChRms[ch] > windowChannelRmsDb[ch]) {
                            windowChannelRmsDb[ch] = blockChRms[ch]
                        }
                    }
                }
                if (blockTelemetry.trackedObject.active || !lastTrackedObject.active) {
                    lastTrackedObject = blockTelemetry.trackedObject
                }

                blocksInWindow++
                if (blocksInWindow >= TELEMETRY_INTERVAL_BLOCKS) {
                    val totalFrames = (blocksInWindow * blockSize).toDouble()
                    val leftRms = sqrt(sumLeftSq / totalFrames).toFloat()
                    val rightRms = sqrt(sumRightSq / totalFrames).toFloat()
                    val leftDb = linearToDbFs(leftRms)
                    val rightDb = linearToDbFs(rightRms)

                    val rawPosUs = source.positionMs.coerceAtLeast(0L) * 1000L
                    val latencyUs = estimateOutputLatencyUs(
                        track = track,
                        framesWrittenIncludingCurrent = framesWrittenToTrack + blockSize.toLong(),
                        sampleRate = sampleRate,
                        timestampScratch = audioTimestamp,
                    )
                    val compensatedUs = if (
                        source.durationMs > 0L &&
                        isLooping &&
                        rawPosUs < latencyUs &&
                        framesWrittenToTrack > sampleRate / 2L
                    ) {
                        (source.durationMs * 1000L + rawPosUs - latencyUs).coerceAtLeast(0L)
                    } else {
                        (rawPosUs - latencyUs).coerceAtLeast(0L)
                    }
                    val baseSnapshot = processor.captureRoomSnapshot()
                    val roomSnapshot = if (source.hasAtmosOamdData) {
                        val oamdFrame = source.sampleAtmosOamdAtUs(compensatedUs)
                        if (oamdFrame != null) {
                            val objs = oamdFrame.objects
                            baseSnapshot.copy(
                                trackingSource = ObjectTrackingSource.REAL_ATMOS_OAMD,
                                atmosObjects = objs,
                                atmosBedCount = objs.count { it.isBed && it.active },
                                atmosDynamicObjectCount = objs.count { !it.isBed && it.active },
                            )
                        } else {
                            baseSnapshot.copy(trackingSource = ObjectTrackingSource.CHANNEL_ESTIMATE)
                        }
                    } else {
                        baseSnapshot.copy(trackingSource = ObjectTrackingSource.CHANNEL_ESTIMATE)
                    }

                    _telemetry.value = BinauralTelemetry(
                        blockComputeMicros = maxComputeMicros,
                        blockBudgetMicros = blockBudgetMicros,
                        peakDbFs = linearToDbFs(maxPeak),
                        leftRmsDb = leftDb,
                        rightRmsDb = rightDb,
                        ildDb = leftDb - rightDb,
                        limiterActive = anyLimiter,
                        activeSpeakerMask = orSpeakerMask,
                        channelRmsDb = windowChannelRmsDb.copyOf(),
                        trackedObject = lastTrackedObject,
                        roomSnapshot = roomSnapshot,
                    )
                    publishPlaybackPosition()

                    blocksInWindow = 0
                    sumLeftSq = 0.0
                    sumRightSq = 0.0
                    maxPeak = 0f
                    maxComputeMicros = 0L
                    anyLimiter = false
                    orSpeakerMask = 0
                    windowChannelRmsDb.fill(-96f)
                    lastTrackedObject = SpatialPoint()
                }

                val written = track.write(interleaved, 0, interleaved.size, AudioTrack.WRITE_BLOCKING)
                if (written < 0) {
                    break
                }
                framesWrittenToTrack += (written / 2).toLong()
            }
        } finally {
            runCatching {
                track?.pause()
                track?.flush()
                track?.stop()
            }
            runCatching { track?.release() }
            paused.set(false)
            running.set(false)
            _isPlaying.value = false
            _telemetry.value = BinauralTelemetry()
            publishPlaybackPosition()
        }
    }

    private fun applyPendingUpdates(
        track: AudioTrack?,
        onTrackFlushed: () -> Unit = {},
    ): Boolean {
        var sourceSwapped = false
        pendingSource.getAndSet(null)?.let { swap ->
            val prev = activeSource
            activeSource = swap.source
            swap.source.setSurround51Mapping(currentSurround51Mapping)
            swap.source.setLooping(isLooping)
            processor.resetState()
            if (swap.closePrevious && prev !== swap.source) {
                runCatching { prev.close() }
            }
            publishPlaybackPosition()
            sourceSwapped = true
        }
        pendingPack.getAndSet(null)?.let { pack ->
            processor.setPack(pack)
        }
        pendingParams.getAndSet(null)?.let { params ->
            processor.setParams(params)
            activeSource.setSurround51Mapping(params.surround51Mapping)
        }
        pendingSurround51Mapping.getAndSet(null)?.let { mapping ->
            activeSource.setSurround51Mapping(mapping)
        }
        val seekMs = pendingSeekMs.getAndSet(-1L)
        if (seekMs >= 0L) {
            val wasPlaying = track?.playState == AudioTrack.PLAYSTATE_PLAYING
            if (wasPlaying) {
                runCatching { track?.pause() }
            }
            runCatching { track?.flush() }
            onTrackFlushed()
            activeSource.seekToMs(seekMs)
            processor.resetState()
            if (wasPlaying && !paused.get()) {
                runCatching { track?.play() }
            }
            publishPlaybackPosition()
        }
        pendingPing.getAndSet(null)?.let { speaker ->
            activeSource.triggerSpeakerPing(speaker)
        }
        return sourceSwapped
    }

    private fun publishPlaybackPosition() {
        val src = activeSource
        _playbackPosition.value = PlaybackPosition(
            positionMs = src.positionMs,
            durationMs = src.durationMs,
            isPaused = paused.get(),
            isLooping = isLooping,
        )
    }

    companion object {
        private const val TELEMETRY_INTERVAL_BLOCKS = 12 // 12 * 256 / 48000 = 64 ms (~15.6 Hz)

        private val HEADPHONE_DEVICE_TYPES = intArrayOf(
            AudioDeviceInfo.TYPE_WIRED_HEADPHONES,
            AudioDeviceInfo.TYPE_WIRED_HEADSET,
            AudioDeviceInfo.TYPE_BLUETOOTH_A2DP,
            AudioDeviceInfo.TYPE_BLUETOOTH_SCO,
            AudioDeviceInfo.TYPE_USB_HEADSET,
            AudioDeviceInfo.TYPE_BLE_HEADSET,
        )

        fun isHeadphoneOutputConnected(context: Context): Boolean {
            val audioManager = context.getSystemService(Context.AUDIO_SERVICE) as? AudioManager
                ?: return false
            val outputs = audioManager.getDevices(AudioManager.GET_DEVICES_OUTPUTS)
            return outputs.any { device -> device.type in HEADPHONE_DEVICE_TYPES }
        }

        private fun linearToDbFs(linear: Float): Float {
            val clamped = linear.coerceAtLeast(1e-6f)
            return (20.0 * log10(clamped.toDouble())).toFloat().coerceAtLeast(-120f)
        }

        private fun estimateOutputLatencyUs(
            track: AudioTrack,
            framesWrittenIncludingCurrent: Long,
            sampleRate: Int,
            timestampScratch: AudioTimestamp,
        ): Long {
            val safeRate = sampleRate.coerceAtLeast(1).toLong()
            val maxLatencyFrames = safeRate * 2L
            val fallbackFrames = track.bufferSizeInFrames.toLong().coerceAtLeast(0L) / 2L

            val hasTimestamp = runCatching { track.getTimestamp(timestampScratch) }.getOrDefault(false)
            if (hasTimestamp && timestampScratch.framePosition > 0L) {
                val ageNanos = (System.nanoTime() - timestampScratch.nanoTime).coerceAtLeast(0L)
                if (ageNanos < 2_000_000_000L) {
                    val presentedFrame = timestampScratch.framePosition +
                        (ageNanos * safeRate) / 1_000_000_000L
                    val queuedFrames = framesWrittenIncludingCurrent - presentedFrame
                    if (queuedFrames in 0L..maxLatencyFrames) {
                        return (queuedFrames * 1_000_000L) / safeRate
                    }
                }
            }

            val playbackHead = track.playbackHeadPosition.toLong() and 0xFFFF_FFFFL
            val bufferedFrames = framesWrittenIncludingCurrent - playbackHead
            val estimatedFrames = if (bufferedFrames in 0L..maxLatencyFrames && framesWrittenIncludingCurrent > 0L) {
                bufferedFrames
            } else {
                fallbackFrames
            }
            return (estimatedFrames * 1_000_000L) / safeRate
        }
    }
}

fun isHeadphoneOutputConnected(context: Context): Boolean =
    HrirAudioPlayer.isHeadphoneOutputConnected(context)
