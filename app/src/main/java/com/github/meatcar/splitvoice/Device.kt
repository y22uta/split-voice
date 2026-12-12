package com.github.meatcar.splitvoice

import android.content.Context
import android.media.AudioDeviceInfo
import android.os.Bundle
import org.json.JSONObject

@JvmRecord
data class Device(val id: Int, val input: Boolean, val type: Int, val address: String, val name: String) {
    fun label(context: Context): String = when (type) {
        AudioDeviceInfo.TYPE_BUILTIN_MIC -> context.getString(R.string.phone_mic)
        AudioDeviceInfo.TYPE_BUILTIN_SPEAKER -> context.getString(R.string.phone_speaker)
        AudioDeviceInfo.TYPE_BUILTIN_EARPIECE -> context.getString(R.string.phone_earpiece)
        AudioDeviceInfo.TYPE_BLUETOOTH_A2DP, AudioDeviceInfo.TYPE_BLUETOOTH_SCO -> {
            val typeLabel = Diagnostics.type(type)
            if (name.isBlank()) typeLabel else context.getString(R.string.device_name_with_type, name, typeLabel)
        }
        else -> name.ifBlank { Diagnostics.type(type) }
    }

    fun selectable(): Boolean = type in if (input) MICS else OUTPUTS

    // NOTE: USB addresses change between plugs; model name finds the same receiver again
    fun key(): String {
        val prefix = (if (input) "in:" else "out:") + type
        if (type in BUILT_IN) return prefix
        return prefix + ":" + if (type in BLUETOOTH) address else name
    }

    fun sameEndpoint(other: Device?): Boolean =
        other != null && input == other.input && type == other.type && address == other.address

    fun toBundle(): Bundle = Bundle().apply {
        putInt("id", id)
        putBoolean("input", input)
        putInt("type", type)
        putString("address", address)
        putString("name", name)
    }

    fun toJson(): JSONObject =
        JSONObject().put("input", input).put("type", type).put("address", address).put("name", name)

    companion object {
        private val MICS = setOf(AudioDeviceInfo.TYPE_BUILTIN_MIC, AudioDeviceInfo.TYPE_USB_DEVICE,
            AudioDeviceInfo.TYPE_USB_HEADSET, AudioDeviceInfo.TYPE_USB_ACCESSORY, AudioDeviceInfo.TYPE_WIRED_HEADSET,
            AudioDeviceInfo.TYPE_BLE_HEADSET, AudioDeviceInfo.TYPE_BLUETOOTH_SCO, AudioDeviceInfo.TYPE_LINE_ANALOG,
            AudioDeviceInfo.TYPE_LINE_DIGITAL)
        val EXTERNAL_MICS = setOf(AudioDeviceInfo.TYPE_USB_DEVICE, AudioDeviceInfo.TYPE_USB_HEADSET,
            AudioDeviceInfo.TYPE_WIRED_HEADSET)
        val HEADPHONES = setOf(AudioDeviceInfo.TYPE_BLE_HEADSET, AudioDeviceInfo.TYPE_HEARING_AID,
            AudioDeviceInfo.TYPE_WIRED_HEADSET, AudioDeviceInfo.TYPE_WIRED_HEADPHONES, AudioDeviceInfo.TYPE_USB_HEADSET,
            AudioDeviceInfo.TYPE_BLUETOOTH_SCO)
        private val OUTPUTS = setOf(AudioDeviceInfo.TYPE_BUILTIN_SPEAKER, AudioDeviceInfo.TYPE_BUILTIN_EARPIECE,
            AudioDeviceInfo.TYPE_BLE_HEADSET, AudioDeviceInfo.TYPE_BLE_SPEAKER, AudioDeviceInfo.TYPE_HEARING_AID,
            AudioDeviceInfo.TYPE_WIRED_HEADSET, AudioDeviceInfo.TYPE_WIRED_HEADPHONES, AudioDeviceInfo.TYPE_USB_HEADSET,
            AudioDeviceInfo.TYPE_USB_DEVICE, AudioDeviceInfo.TYPE_BLUETOOTH_SCO,
            AudioDeviceInfo.TYPE_BLUETOOTH_A2DP)
        private val BUILT_IN = setOf(AudioDeviceInfo.TYPE_BUILTIN_MIC, AudioDeviceInfo.TYPE_BUILTIN_SPEAKER,
            AudioDeviceInfo.TYPE_BUILTIN_EARPIECE)
        private val BLUETOOTH = setOf(AudioDeviceInfo.TYPE_BLE_HEADSET, AudioDeviceInfo.TYPE_BLE_SPEAKER,
            AudioDeviceInfo.TYPE_HEARING_AID, AudioDeviceInfo.TYPE_BLUETOOTH_SCO,
            AudioDeviceInfo.TYPE_BLUETOOTH_A2DP)

        fun of(info: AudioDeviceInfo) =
            Device(info.id, info.isSource, info.type, info.address.orEmpty(), info.productName.toString())

        fun fromBundle(bundle: Bundle?): Device? = bundle?.let {
            Device(it.getInt("id"), it.getBoolean("input"), it.getInt("type"), it.getString("address").orEmpty(),
                it.getString("name").orEmpty())
        }

        fun bundles(devices: List<Device>): ArrayList<Bundle> = devices.mapTo(ArrayList()) { it.toBundle() }

        @JvmStatic fun fromBundles(bundle: Bundle, key: String): List<Device> =
            bundle.getParcelableArrayList(key, Bundle::class.java).orEmpty().mapNotNull(::fromBundle)

        fun fromJson(json: JSONObject) = Device(0, json.optBoolean("input"), json.optInt("type"),
            json.optString("address"), json.optString("name"))
    }
}
