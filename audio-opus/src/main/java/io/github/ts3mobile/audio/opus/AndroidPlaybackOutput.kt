package io.github.ts3mobile.audio.opus

import android.media.AudioAttributes
import android.media.AudioDeviceInfo
import android.media.AudioFormat
import android.media.AudioRouting
import android.media.AudioTrack
import android.os.Build
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import kotlin.math.max

internal class AndroidPlaybackOutput(
    preferredDevice: AudioDeviceInfo?,
    private val onRoutingChanged: (AndroidPlaybackOutput) -> Unit,
    private val routeGuard: BluetoothPlaybackGuard,
    private val onUnsafeRoute: (AndroidPlaybackOutput) -> Unit,
    private val stats: ReceiveStats? = null,
    private val standardBluetoothExperiment: Boolean = true,
) : PlaybackOutput {
    private val track: AudioTrack
    private val routingListener: AudioRouting.OnRoutingChangedListener
    private val outputLock = Any()
    private val routeController: PlaybackRouteController
    private val bluetoothExpected =
        routeGuard.expectsBluetooth() ||
            preferredDevice?.let { AudioRouteDevices.routeKindForDeviceType(it.type) } == AudioRouteKind.BLUETOOTH
    private val useStandardBluetoothTrack = bluetoothExpected && standardBluetoothExperiment
    private var reportedUnderruns = 0
    private var performanceModeObserved = false

    @Volatile
    private var routedDeviceId: Int? = null

    override val routedKind: AudioRouteKind? get() = routeController.routedKind

    init {
        val minimumBytes =
            AudioTrack.getMinBufferSize(
                SAMPLE_RATE,
                AudioFormat.CHANNEL_OUT_MONO,
                AudioFormat.ENCODING_PCM_16BIT,
            )
        check(minimumBytes > 0) { "Unable to determine audio buffer size: $minimumBytes" }
        val performanceMode = playbackPerformanceMode(bluetoothExpected, standardBluetoothExperiment)
        val bufferSizeBytes = playbackBufferSizeBytes(minimumBytes, useStandardBluetoothTrack)
        track =
            AudioTrack.Builder()
                .setAudioAttributes(voicePlaybackAudioAttributes(routeGuard.expectsBluetoothCall()))
                .setAudioFormat(
                    AudioFormat.Builder()
                        .setEncoding(AudioFormat.ENCODING_PCM_16BIT)
                        .setSampleRate(SAMPLE_RATE)
                        .setChannelMask(AudioFormat.CHANNEL_OUT_MONO)
                        .build(),
                )
                .setBufferSizeInBytes(bufferSizeBytes)
                .setTransferMode(AudioTrack.MODE_STREAM)
                .setPerformanceMode(performanceMode)
                .build()
        if (track.state != AudioTrack.STATE_INITIALIZED) {
            track.release()
            error("Unable to initialize audio output")
        }
        routeController =
            PlaybackRouteController(
                routeGuard = routeGuard,
                lock = outputLock,
                clockMs = SystemClock::elapsedRealtime,
                readRoutedDeviceType = { track.routedDevice?.type },
                setTrackVolume = { volume -> track.setVolume(volume) },
                onUnsafeRoute = { onUnsafeRoute(this) },
                stats = stats,
                onAllowedRouteObserved = { observePerformanceMode() },
                requiresBluetoothUpgrade = { kind ->
                    standardBluetoothExperiment && !useStandardBluetoothTrack && kind == AudioRouteKind.BLUETOOTH
                },
                onBluetoothUpgradeRequired = { onRoutingChanged(this) },
            )
        try {
            setPreferredDevice(preferredDevice)
            if (useStandardBluetoothTrack && Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
                val bufferFrames = track.bufferSizeInFrames
                if (bufferFrames > 0) {
                    track.setStartThresholdInFrames(minOf(bufferFrames, BLUETOOTH_START_THRESHOLD_FRAMES).coerceAtLeast(1))
                }
            }
            routeController.initializeVolume()
            routingListener =
                AudioRouting.OnRoutingChangedListener { routing ->
                    routeController.onRoutingChanged()
                    val deviceId = routing.routedDevice?.id
                    if (deviceId != null) {
                        val previous = routedDeviceId
                        routedDeviceId = deviceId
                        if (previous != null && previous != deviceId) onRoutingChanged(this)
                    }
                }
            track.addOnRoutingChangedListener(routingListener, Handler(Looper.getMainLooper()))
        } catch (error: RuntimeException) {
            track.release()
            throw error
        }
    }

    override val playbackHead: Long get() = track.playbackHeadPosition.toLong() and 0xffff_ffffL

    override fun sampleClock(): AudioSampleClock? = AndroidAudioClocks.playback(track)

    override fun pollDiagnostics() =
        synchronized(outputLock) {
            pollDiagnosticsLocked()
        }

    private fun pollDiagnosticsLocked() {
        if (!routeController.isClosed && stats != null) {
            reportedUnderruns = stats.measureUnderruns(reportedUnderruns) { track.underrunCount }
        }
    }

    override fun start() = track.play()

    override val routeReady: Boolean get() = routeController.isRouteReady()

    override fun muteImmediately() = routeController.muteImmediately()

    override fun write(
        samples: ShortArray,
        offset: Int,
        count: Int,
    ): Int =
        routeController.writeGuarded {
            track.write(samples, offset, count, AudioTrack.WRITE_NON_BLOCKING)
        }

    private fun observePerformanceMode() {
        if (performanceModeObserved) return
        performanceModeObserved = true
        val diagnostics = stats ?: return
        val mode =
            try {
                track.performanceMode
            } catch (_: IllegalStateException) {
                diagnostics.count(AudioReceiveCounter.DIAGNOSTIC_READ_FAILURES)
                return
            }
        diagnostics.observer?.onEvent(AudioDiagnosticEventKind.OUTPUT_PERFORMANCE_MODE, mode.toLong())
    }

    override fun discard() =
        routeController.discard {
            track.pause()
            track.flush()
            routedDeviceId = null
        }

    fun setPreferredDevice(device: AudioDeviceInfo?) {
        synchronized(outputLock) {
            routeController.invalidateForPreferredDevice()
            if (!track.setPreferredDevice(device)) {
                System.err.println("TS3_AUDIO: playback device preference was rejected")
            }
        }
    }

    override fun close() =
        routeController.close(
            beforeRelease = { pollDiagnosticsLocked() },
            release = {
                try {
                    track.removeOnRoutingChangedListener(routingListener)
                } finally {
                    track.release()
                }
            },
        )

    private companion object {
        const val SAMPLE_RATE = 48_000
    }
}

/**
 * Owns output route validation, bluetooth wait/safety mute enforcement, volume deduplication,
 * and steady-state polling throttling shared cleanly across [PlaybackOutput.routeReady] and writes.
 */
internal class PlaybackRouteController(
    private val routeGuard: BluetoothPlaybackGuard,
    private val routeRevision: Long = routeGuard.revision(),
    private val lock: Any = Any(),
    private val clockMs: () -> Long,
    private val readRoutedDeviceType: () -> Int?,
    private val setTrackVolume: (Float) -> Unit,
    private val onUnsafeRoute: () -> Unit,
    private val stats: ReceiveStats? = null,
    private val onAllowedRouteObserved: (AudioRouteKind) -> Unit = {},
    private val routeThrottle: PlaybackRouteCheckThrottle = PlaybackRouteCheckThrottle(),
    private val requiresBluetoothUpgrade: (AudioRouteKind) -> Boolean = { false },
    private val onBluetoothUpgradeRequired: () -> Unit = {},
) {
    private var silenced = false
    private var bluetoothUpgradeRequested = false

    @Volatile
    var isClosed = false
        private set
    private var appliedVolume = Float.NaN
    private var bluetoothWaitStartedAt: Long? = null

    @Volatile
    var routedKind: AudioRouteKind? = null
        private set

    fun initializeVolume() {
        synchronized(lock) { applyVolumeLocked(0f) }
    }

    fun isRouteReady(): Boolean = checkRoute(forceCheck = false)

    fun onRoutingChanged(): Boolean {
        synchronized(lock) { routeThrottle.invalidate() }
        return checkRoute(forceCheck = true)
    }

    fun invalidateForPreferredDevice() {
        synchronized(lock) { routeThrottle.invalidate() }
    }

    fun muteImmediately() {
        synchronized(lock) {
            if (isClosed) return
            silenced = true
            routeThrottle.invalidate()
            applyVolumeLocked(0f)
            stats?.confirmOutputDevice(null)
        }
    }

    fun writeGuarded(writeSamples: () -> Int): Int {
        var unsafeRoute = false
        var upgradeBluetooth = false
        val written =
            synchronized(lock) {
                val decision = evaluateIfDueLocked(clockMs(), forceCheck = false) { upgradeBluetooth = true }
                if (decision == PlaybackRouteDecision.ALLOW) {
                    writeSamples()
                } else {
                    unsafeRoute = decision == PlaybackRouteDecision.MUTE
                    0
                }
            }
        if (unsafeRoute) onUnsafeRoute()
        if (upgradeBluetooth) onBluetoothUpgradeRequired()
        return written
    }

    fun discard(afterMute: () -> Unit) {
        synchronized(lock) {
            if (isClosed) return
            silenced = true
            routeThrottle.invalidate()
            applyVolumeLocked(0f)
            afterMute()
            stats?.confirmOutputDevice(null)
        }
    }

    fun close(
        beforeRelease: () -> Unit,
        release: () -> Unit,
    ) {
        synchronized(lock) {
            if (isClosed) return
            silenced = true
            routeThrottle.invalidate()
            beforeRelease()
            try {
                applyVolumeLocked(0f)
            } finally {
                release()
                isClosed = true
                routedKind = null
                stats?.observeRoute(null)
                stats?.confirmOutputDevice(null)
            }
        }
    }

    private fun checkRoute(forceCheck: Boolean): Boolean {
        var upgradeBluetooth = false
        val decision =
            synchronized(lock) {
                evaluateIfDueLocked(clockMs(), forceCheck = forceCheck) { upgradeBluetooth = true }
            }
        if (decision == PlaybackRouteDecision.MUTE) onUnsafeRoute()
        if (upgradeBluetooth) onBluetoothUpgradeRequired()
        return decision == PlaybackRouteDecision.ALLOW
    }

    private fun evaluateIfDueLocked(
        nowMs: Long,
        forceCheck: Boolean,
        onUpgradeTriggered: () -> Unit = {},
    ): PlaybackRouteDecision {
        if (isClosed || silenced) return PlaybackRouteDecision.WAIT_FOR_BLUETOOTH
        val requireLiveCheck = routeGuard.requiresLiveRouteCheck()
        if (!forceCheck && !requireLiveCheck && routeGuard.revision() == routeRevision && !routeThrottle.shouldCheck(nowMs)) {
            return PlaybackRouteDecision.ALLOW
        }
        val deviceType = readRoutedDeviceType()
        val kind = deviceType?.let(AudioRouteDevices::routeKindForDeviceType)
        routedKind = kind
        stats?.observeRoute(kind)
        val waitStarted = bluetoothWaitStartedAt
        val timedOut = waitStarted != null && nowMs - waitStarted >= BLUETOOTH_ROUTE_TIMEOUT_MS
        val rawDecision = routeGuard.evaluate(kind, routeRevision, timedOut, deviceType == AudioDeviceInfo.TYPE_BLUETOOTH_SCO)
        if (rawDecision == PlaybackRouteDecision.ALLOW && kind != null && requiresBluetoothUpgrade(kind)) {
            routeThrottle.invalidate()
            bluetoothWaitStartedAt = null
            applyVolumeLocked(0f)
            stats?.confirmOutputDevice(null)
            if (!bluetoothUpgradeRequested) {
                bluetoothUpgradeRequested = true
                onUpgradeTriggered()
            }
            return PlaybackRouteDecision.WAIT_FOR_BLUETOOTH
        }
        return rawDecision.also { decision ->
            val allowed = decision == PlaybackRouteDecision.ALLOW
            if (decision == PlaybackRouteDecision.MUTE) silenced = true
            if (routeGuard.requiresLiveRouteCheck()) {
                routeThrottle.invalidate()
            } else {
                routeThrottle.record(allowed, nowMs)
            }
            bluetoothWaitStartedAt = if (decision == PlaybackRouteDecision.WAIT_FOR_BLUETOOTH) waitStarted ?: nowMs else null
            applyVolumeLocked(if (allowed) 1f else 0f)
            stats?.confirmOutputDevice(if (allowed) actualAudioDevice(deviceType) else null)
            if (allowed && kind != null) onAllowedRouteObserved(kind)
        }
    }

    private fun applyVolumeLocked(targetVolume: Float) {
        if (appliedVolume == targetVolume) return
        setTrackVolume(targetVolume)
        appliedVolume = targetVolume
    }

    private companion object {
        const val BLUETOOTH_ROUTE_TIMEOUT_MS = 5_000L
    }
}

/**
 * Limits steady-state synchronous `track.routedDevice` polling on hot playback writes
 * while still verifying immediately on startup, invalidation, or unsafe/pending routes.
 */
internal class PlaybackRouteCheckThrottle(
    private val intervalMs: Long = STEADY_ROUTE_CHECK_INTERVAL_MS,
) {
    private var dirty = true
    private var lastAllowed = false
    private var lastCheckedAtMs = Long.MIN_VALUE

    fun shouldCheck(nowMs: Long): Boolean =
        dirty || !lastAllowed || lastCheckedAtMs == Long.MIN_VALUE || nowMs - lastCheckedAtMs >= intervalMs

    fun record(
        allowed: Boolean,
        nowMs: Long,
    ) {
        lastAllowed = allowed
        lastCheckedAtMs = nowMs
        dirty = !allowed
    }

    fun invalidate() {
        dirty = true
        lastAllowed = false
    }

    companion object {
        const val STEADY_ROUTE_CHECK_INTERVAL_MS = 250L
    }
}

private const val BYTES_PER_SAMPLE = 2
internal const val DEFAULT_MIN_BUFFER_BYTES = TalkerJitterPipeline.MIX_TICK_SAMPLES * BYTES_PER_SAMPLE * 4
internal const val BLUETOOTH_BUFFER_MULTIPLIER = 4
internal const val BLUETOOTH_MIN_BUFFER_SAMPLES = 7_680
internal const val BLUETOOTH_MAX_BUFFER_SAMPLES = 11_520
internal const val BLUETOOTH_MIN_BUFFER_BYTES = BLUETOOTH_MIN_BUFFER_SAMPLES * BYTES_PER_SAMPLE
internal const val BLUETOOTH_MAX_BUFFER_BYTES = BLUETOOTH_MAX_BUFFER_SAMPLES * BYTES_PER_SAMPLE
internal const val BLUETOOTH_START_THRESHOLD_FRAMES = 2_400

internal fun voicePlaybackAudioAttributes(bluetoothCall: Boolean = false): AudioAttributes =
    AudioAttributes.Builder()
        .setUsage(if (bluetoothCall) AudioAttributes.USAGE_VOICE_COMMUNICATION else AudioAttributes.USAGE_MEDIA)
        .setContentType(AudioAttributes.CONTENT_TYPE_SPEECH)
        .apply {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) setAllowedCapturePolicy(AudioAttributes.ALLOW_CAPTURE_BY_NONE)
        }
        .build()

internal fun playbackPerformanceMode(
    bluetoothExpected: Boolean,
    standardBluetoothExperiment: Boolean = true,
): Int =
    if (bluetoothExpected && standardBluetoothExperiment) {
        AudioTrack.PERFORMANCE_MODE_NONE
    } else {
        AudioTrack.PERFORMANCE_MODE_LOW_LATENCY
    }

internal fun playbackBufferSizeBytes(
    minimumBytes: Int,
    bluetoothExpected: Boolean,
): Int {
    require(minimumBytes > 0) { "Invalid minimum audio buffer size: $minimumBytes" }
    val raw =
        if (bluetoothExpected) {
            val scaled =
                (minimumBytes.toLong() * BLUETOOTH_BUFFER_MULTIPLIER)
                    .coerceIn(BLUETOOTH_MIN_BUFFER_BYTES.toLong(), BLUETOOTH_MAX_BUFFER_BYTES.toLong())
                    .toInt()
            max(minimumBytes, scaled)
        } else {
            max(minimumBytes, DEFAULT_MIN_BUFFER_BYTES)
        }
    return if (raw % BYTES_PER_SAMPLE != 0 && raw < Int.MAX_VALUE) raw + 1 else raw
}
