package io.github.ts3mobile.audio.opus

import android.content.Context
import android.content.IntentFilter
import android.media.AudioDeviceInfo
import android.media.AudioManager
import android.os.Build
import android.os.SystemClock

internal interface BluetoothCallPlatform {
    val sdkInt: Int
    var mode: Int
    var scoOn: Boolean
    val scoState: Int?
    val communicationDeviceId: Int?
    var speakerphoneOn: Boolean
        get() = false
        set(_) {}
    val hasWiredOrUsbOutput: Boolean
        get() = false

    fun startSco()

    fun stopSco()

    fun selectCommunicationDevice(routeId: Int): Boolean

    fun selectSystemCommunicationDevice(
        kind: AudioRouteKind,
        routeId: Int,
    ): Boolean = true

    fun clearCommunicationDevice()
}

@Suppress("DEPRECATION")
internal class BluetoothCallRoute(
    private val platform: BluetoothCallPlatform,
    private val ownership: Ownership = Ownership(),
    private val clockMs: () -> Long,
) {
    internal class Ownership {
        var current: BluetoothCallRoute? = null
    }

    private var requestedRoute: Int? = null
    private var systemCallActive = false
    private var requestedAt = 0L
    private var observedLegacyState: Int? = null

    /** Pending legacy requests still rely on the live output guard before writing PCM. */
    fun canReuse(routeId: Int): Boolean =
        synchronized(ownership) {
            if (ownership.current !== this || requestedRoute != routeId || platform.mode != AudioManager.MODE_IN_COMMUNICATION) {
                return@synchronized false
            }
            if (platform.sdkInt >= Build.VERSION_CODES.S) return@synchronized platform.communicationDeviceId == routeId
            if (!platform.scoOn) return@synchronized false
            val state = platform.scoState
            if (state == AudioManager.SCO_AUDIO_STATE_CONNECTED || state == AudioManager.SCO_AUDIO_STATE_CONNECTING) {
                observedLegacyState = state
            }
            if (state == AudioManager.SCO_AUDIO_STATE_CONNECTED) return@synchronized true
            if (observedLegacyState != null && state != AudioManager.SCO_AUDIO_STATE_CONNECTING) return@synchronized false
            // The sticky state can still describe the previous request until Bluetooth handles this one.
            clockMs() - requestedAt < LEGACY_STARTUP_MS
        }

    fun select(routeId: Int): Boolean =
        synchronized(ownership) {
            val mode = platform.mode
            if (mode != AudioManager.MODE_NORMAL && mode != AudioManager.MODE_IN_COMMUNICATION) return@synchronized false
            // Android 8 counts startSco calls against the same AudioManager callback.
            if (platform.sdkInt < Build.VERSION_CODES.S) {
                val previous = ownership.current
                if (previous !== null && previous !== this) {
                    previous.clear()
                } else if (systemCallActive) {
                    platform.speakerphoneOn = false
                }
            }
            ownership.current = this
            requestedRoute = routeId
            systemCallActive = false
            requestedAt = clockMs()
            observedLegacyState = null
            platform.mode = AudioManager.MODE_IN_COMMUNICATION
            if (platform.sdkInt >= Build.VERSION_CODES.S) return@synchronized platform.selectCommunicationDevice(routeId)
            platform.startSco()
            platform.scoOn = true
            true
        }

    fun selectSystemCall(
        kind: AudioRouteKind,
        routeId: Int,
    ): Boolean =
        synchronized(ownership) {
            val mode = platform.mode
            if (mode != AudioManager.MODE_NORMAL && mode != AudioManager.MODE_IN_COMMUNICATION) return@synchronized false
            if (platform.sdkInt < Build.VERSION_CODES.S) {
                val previous = ownership.current
                if (previous !== null && previous !== this) {
                    previous.clear()
                } else if (requestedRoute != null) {
                    try {
                        if (platform.mode == AudioManager.MODE_IN_COMMUNICATION) platform.scoOn = false
                    } finally {
                        platform.stopSco()
                    }
                }
            }
            ownership.current = this
            requestedRoute = null
            systemCallActive = true
            observedLegacyState = null
            platform.mode = AudioManager.MODE_IN_COMMUNICATION
            if (platform.sdkInt >= Build.VERSION_CODES.S) {
                return@synchronized platform.selectSystemCommunicationDevice(kind, routeId)
            }
            val useSpeaker =
                kind == AudioRouteKind.SPEAKER ||
                    (kind == AudioRouteKind.SYSTEM && !platform.hasWiredOrUsbOutput)
            platform.speakerphoneOn = useSpeaker
            true
        }

    fun clear() =
        synchronized(ownership) {
            if (ownership.current !== this) return@synchronized
            val hadSco = requestedRoute != null
            val hadSystemCall = systemCallActive
            try {
                if (platform.sdkInt >= Build.VERSION_CODES.S) {
                    platform.clearCommunicationDevice()
                } else {
                    if (hadSystemCall && platform.mode == AudioManager.MODE_IN_COMMUNICATION) {
                        platform.speakerphoneOn = false
                    }
                    if (hadSco) {
                        try {
                            if (platform.mode == AudioManager.MODE_IN_COMMUNICATION) platform.scoOn = false
                        } finally {
                            platform.stopSco()
                        }
                    }
                }
            } finally {
                // Releases this process's mode request while preserving telephony's owner.
                platform.mode = AudioManager.MODE_NORMAL
            }
            requestedRoute = null
            systemCallActive = false
            ownership.current = null
        }

    private companion object {
        const val LEGACY_STARTUP_MS = 1_500L
    }
}

@Suppress("DEPRECATION")
internal class AndroidBluetoothCallPlatform(private val context: Context, private val manager: AudioManager) : BluetoothCallPlatform {
    val route = BluetoothCallRoute(this, processRouteOwnership, SystemClock::elapsedRealtime)
    override val sdkInt: Int get() = Build.VERSION.SDK_INT
    override var mode: Int
        get() = manager.mode
        set(value) {
            manager.mode = value
        }
    override var scoOn: Boolean
        get() = manager.isBluetoothScoOn
        set(value) {
            manager.isBluetoothScoOn = value
        }
    override var speakerphoneOn: Boolean
        get() = manager.isSpeakerphoneOn
        set(value) {
            manager.isSpeakerphoneOn = value
        }
    override val hasWiredOrUsbOutput: Boolean
        get() =
            manager.getDevices(AudioManager.GET_DEVICES_OUTPUTS).any { device ->
                val kind = AudioRouteDevices.routeKindForDeviceType(device.type)
                kind == AudioRouteKind.WIRED || kind == AudioRouteKind.USB
            }
    override val scoState: Int?
        get() =
            context.registerReceiver(null, IntentFilter(AudioManager.ACTION_SCO_AUDIO_STATE_UPDATED))
                ?.getIntExtra(AudioManager.EXTRA_SCO_AUDIO_STATE, AudioManager.SCO_AUDIO_STATE_ERROR)
    override val communicationDeviceId: Int?
        get() = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) manager.communicationDevice?.id else null

    fun outputs(): List<AudioDeviceInfo> {
        val outputs =
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
                manager.availableCommunicationDevices
            } else {
                manager.getDevices(AudioManager.GET_DEVICES_OUTPUTS).toList()
            }.filter { it.type == AudioDeviceInfo.TYPE_BLUETOOTH_SCO }
        return if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) outputs else listOfNotNull(outputs.singleOrNull())
    }

    override fun startSco() = manager.startBluetoothSco()

    override fun stopSco() = manager.stopBluetoothSco()

    override fun selectCommunicationDevice(routeId: Int): Boolean =
        Build.VERSION.SDK_INT >= Build.VERSION_CODES.S &&
            outputs().firstOrNull { it.id == routeId }?.let(manager::setCommunicationDevice) == true

    override fun selectSystemCommunicationDevice(
        kind: AudioRouteKind,
        routeId: Int,
    ): Boolean {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.S) return true
        val available = manager.availableCommunicationDevices
        val target =
            when (kind) {
                AudioRouteKind.SPEAKER -> available.firstOrNull { it.type == AudioDeviceInfo.TYPE_BUILTIN_SPEAKER }
                AudioRouteKind.EARPIECE -> available.firstOrNull { it.type == AudioDeviceInfo.TYPE_BUILTIN_EARPIECE }
                AudioRouteKind.SYSTEM ->
                    if (hasWiredOrUsbOutput) {
                        null
                    } else {
                        available.firstOrNull { it.type == AudioDeviceInfo.TYPE_BUILTIN_SPEAKER }
                    }
                AudioRouteKind.WIRED,
                AudioRouteKind.USB,
                ->
                    available.firstOrNull { it.id == routeId }
                        ?: available.firstOrNull { AudioRouteDevices.routeKindForDeviceType(it.type) == kind }
                AudioRouteKind.BLUETOOTH,
                AudioRouteKind.OTHER,
                -> available.firstOrNull { it.id == routeId }
            }
        if (target == null) {
            manager.clearCommunicationDevice()
            return true
        }
        return manager.setCommunicationDevice(target)
    }

    override fun clearCommunicationDevice() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) manager.clearCommunicationDevice()
    }

    private companion object {
        // Service instances use the same application AudioManager and Android route request.
        val processRouteOwnership = BluetoothCallRoute.Ownership()
    }
}
