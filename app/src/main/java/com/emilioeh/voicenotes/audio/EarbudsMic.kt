package com.emilioeh.voicenotes.audio

import android.media.AudioDeviceInfo
import android.media.AudioManager
import android.os.Build

/**
 * Finds connected Bluetooth earbuds or a headset whose mic can record, so a recording made with
 * earbuds in hears the voice next to the mouth instead of a phone in a pocket.
 *
 * Android only records from earbuds when an app asks for them: it turns on the earbuds' call link
 * ([AudioManager.setCommunicationDevice]) and points the recording at their mic. That needs
 * Android 12 or newer; older phones keep using the phone's mic.
 */
object EarbudsMic {

    /** Device types whose mic is a headset or earbuds over Bluetooth, best first. */
    val TYPES = listOf(AudioDeviceInfo.TYPE_BLE_HEADSET, AudioDeviceInfo.TYPE_BLUETOOTH_SCO)

    fun isEarbuds(type: Int) = type in TYPES

    /** The best of [types] to record from, or null when none is earbuds. Pure, for tests. */
    fun pick(types: List<Int>): Int? = TYPES.firstOrNull { it in types }

    /** A short name for the recorder screen, like "Galaxy Buds3 Pro" or "Phone mic". */
    fun label(device: AudioDeviceInfo?): String = when {
        device == null || !isEarbuds(device.type) -> PHONE
        else -> device.productName?.toString()?.trim()?.takeIf { it.isNotEmpty() } ?: "Earbuds"
    }

    const val PHONE = "Phone mic"

    /**
     * Turns on the earbuds' mic link and returns the earbuds' input to record from, or null when
     * none are connected (or the phone is older than Android 12). Call [release] when done.
     */
    fun connect(am: AudioManager): AudioDeviceInfo? {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.S) return null
        return runCatching {
            val comms = am.availableCommunicationDevices
            val type = pick(comms.map { it.type }) ?: return null
            val comm = comms.first { it.type == type }
            if (!am.setCommunicationDevice(comm)) return null
            am.getDevices(AudioManager.GET_DEVICES_INPUTS).firstOrNull { it.type == type }
                ?: run { am.clearCommunicationDevice(); null }
        }.getOrNull()
    }

    /**
     * The name of connected earbuds (or a car or headset) that could record, without switching to
     * them, for the recorder's mic list. Null when there are none or the phone is older than Android 12.
     */
    fun available(am: AudioManager): String? {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.S) return null
        return runCatching {
            val comms = am.availableCommunicationDevices
            val type = pick(comms.map { it.type }) ?: return null
            label(comms.first { it.type == type })
        }.getOrNull()
    }

    /** Gives the earbuds back to music and calls. */
    fun release(am: AudioManager) {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.S) return
        runCatching { am.clearCommunicationDevice() }
    }
}
