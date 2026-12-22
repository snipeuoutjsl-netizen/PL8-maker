package com.pl8maker.midi

import android.content.Context
import android.content.pm.PackageManager
import android.media.midi.MidiDevice
import android.media.midi.MidiDeviceInfo
import android.media.midi.MidiManager
import android.media.midi.MidiOutputPort
import android.media.midi.MidiReceiver
import android.os.Handler
import android.os.Looper
import android.util.Log

/**
 * Listens to every connected MIDI keyboard or pad controller (USB or
 * Bluetooth MIDI) and reports notes. Devices are picked up as they're
 * plugged in; nothing needs setting up.
 *
 * [onNote] runs on a MIDI thread, so the sound starts without waiting for the
 * screen; velocity 0 means the key was released.
 */
class MidiInput(
    private val context: Context,
    private val onNote: (pitch: Int, velocity: Float) -> Unit,
    private val onDevicesChanged: (List<String>) -> Unit,
) {
    private val manager: MidiManager? =
        if (context.packageManager.hasSystemFeature(PackageManager.FEATURE_MIDI)) context.getSystemService(MidiManager::class.java) else null
    private val main = Handler(Looper.getMainLooper())
    private val open = mutableMapOf<Int, Pair<MidiDevice, List<MidiOutputPort>>>()

    private val callback = object : MidiManager.DeviceCallback() {
        override fun onDeviceAdded(device: MidiDeviceInfo) = connect(device)
        override fun onDeviceRemoved(device: MidiDeviceInfo) {
            open.remove(device.id)?.let { (d, ports) -> ports.forEach { runCatching { it.close() } }; runCatching { d.close() } }
            report()
        }
    }

    fun start() {
        val m = manager ?: return
        @Suppress("DEPRECATION")
        m.devices.forEach(::connect)
        @Suppress("DEPRECATION")
        m.registerDeviceCallback(callback, main)
    }

    fun stop() {
        manager?.unregisterDeviceCallback(callback)
        open.values.forEach { (d, ports) -> ports.forEach { runCatching { it.close() } }; runCatching { d.close() } }
        open.clear()
        report()
    }

    private fun connect(info: MidiDeviceInfo) {
        if (info.outputPortCount == 0 || info.id in open) return
        manager?.openDevice(info, { device ->
            if (device == null) return@openDevice
            val ports = (0 until info.outputPortCount).mapNotNull { i ->
                device.openOutputPort(i)?.also { it.connect(MidiNoteParser(onNote)) }
            }
            open[info.id] = device to ports
            Log.i("PL8Midi", "Connected ${name(info)}")
            report()
        }, main)
    }

    private fun report() = onDevicesChanged(open.keys.mapNotNull { id ->
        @Suppress("DEPRECATION")
        manager?.devices?.firstOrNull { it.id == id }?.let(::name)
    })

    private fun name(info: MidiDeviceInfo): String =
        info.properties.getString(MidiDeviceInfo.PROPERTY_NAME)
            ?: info.properties.getString(MidiDeviceInfo.PROPERTY_PRODUCT)
            ?: "MIDI device"

}

/** Reads note on/off messages, including "running status" (status byte left out). */
internal class MidiNoteParser(private val onNote: (pitch: Int, velocity: Float) -> Unit) : MidiReceiver() {
    private var status = 0
    private val data = IntArray(2)
    private var count = 0

    override fun onSend(msg: ByteArray, offset: Int, length: Int, timestamp: Long) {
        for (i in offset until offset + length) {
            val b = msg[i].toInt() and 0xFF
            if (b >= 0xF8) continue                 // clock and other real-time bytes
            if (b >= 0x80) {
                status = if (b < 0xF0) b else 0     // system messages cancel running status
                count = 0
                continue
            }
            if (status == 0) continue
            data[count++] = b
            val type = status and 0xF0
            val needed = if (type == 0xC0 || type == 0xD0) 1 else 2
            if (count < needed) continue
            count = 0
            when (type) {
                0x90 -> onNote(data[0], data[1] / 127f)
                0x80 -> onNote(data[0], 0f)
            }
        }
    }
}
