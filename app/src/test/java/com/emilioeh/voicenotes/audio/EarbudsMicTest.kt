package com.emilioeh.voicenotes.audio

import android.media.AudioDeviceInfo
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class EarbudsMicTest {
    @Test fun noEarbudsMeansPhoneMic() {
        assertNull(EarbudsMic.pick(listOf(AudioDeviceInfo.TYPE_BUILTIN_EARPIECE, AudioDeviceInfo.TYPE_BUILTIN_SPEAKER)))
        assertNull(EarbudsMic.pick(emptyList()))
    }

    @Test fun classicBluetoothEarbudsArePicked() {
        assertEquals(
            AudioDeviceInfo.TYPE_BLUETOOTH_SCO,
            EarbudsMic.pick(listOf(AudioDeviceInfo.TYPE_BUILTIN_EARPIECE, AudioDeviceInfo.TYPE_BLUETOOTH_SCO)),
        )
    }

    @Test fun leAudioEarbudsComeFirst() {
        assertEquals(
            AudioDeviceInfo.TYPE_BLE_HEADSET,
            EarbudsMic.pick(listOf(AudioDeviceInfo.TYPE_BLUETOOTH_SCO, AudioDeviceInfo.TYPE_BLE_HEADSET)),
        )
    }

    @Test fun phoneMicLabelWithoutDevice() {
        assertEquals(EarbudsMic.PHONE, EarbudsMic.label(null))
    }
}
