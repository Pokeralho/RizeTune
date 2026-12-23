package com.rizetune.app.playback

import android.bluetooth.BluetoothA2dp
import android.bluetooth.BluetoothProfile
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.media.AudioDeviceCallback
import android.media.AudioDeviceInfo
import android.media.AudioManager
import android.os.Handler
import android.os.Looper
import android.util.Log
import com.rizetune.app.App
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch

/** What was plugged in. Android can't tell Bluetooth headphones from a speaker or a car: they are one kind. */
enum class Phones { WIRED, BLUETOOTH }

fun phonesOf(type: Int): Phones? = when (type) {
    AudioDeviceInfo.TYPE_WIRED_HEADSET, AudioDeviceInfo.TYPE_WIRED_HEADPHONES, AudioDeviceInfo.TYPE_USB_HEADSET -> Phones.WIRED
    AudioDeviceInfo.TYPE_BLUETOOTH_A2DP, AudioDeviceInfo.TYPE_HEARING_AID, AudioDeviceInfo.TYPE_BLE_HEADSET -> Phones.BLUETOOTH
    else -> null
}

/** Never over a call, over another app's sound, or over our own music. */
fun mayStart(on: Boolean, playing: Boolean, inCall: Boolean, othersPlaying: Boolean) = on && !playing && !inCall && !othersPlaying

/** "Tocar ao conectar o fone": the last queue goes on when headphones are connected. Off until the user turns it on. */
class Headset(private val ctx: Context, private val hub: PlayerHub, private val scope: CoroutineScope) {
    private val prefs = ctx.getSharedPreferences("settings", 0)
    private val am = ctx.getSystemService(AudioManager::class.java)
    var wired: Boolean
        get() = prefs.getBoolean("playOnWired", false)
        set(v) = prefs.edit().putBoolean("playOnWired", v).apply()
    var bluetooth: Boolean
        get() = prefs.getBoolean("playOnBluetooth", false)
        set(v) = prefs.edit().putBoolean("playOnBluetooth", v).apply()
    private fun on(p: Phones) = if (p == Phones.WIRED) wired else bluetooth
    private fun connected(p: Phones) = am.getDevices(AudioManager.GET_DEVICES_OUTPUTS).any { phonesOf(it.type) == p }

    /** Listens while the app is alive. Android first lists what is already connected: those are not news. */
    fun watch() {
        val known = am.getDevices(AudioManager.GET_DEVICES_OUTPUTS).mapTo(HashSet()) { it.id }
        am.registerAudioDeviceCallback(object : AudioDeviceCallback() {
            override fun onAudioDevicesAdded(added: Array<AudioDeviceInfo>) {
                val new = added.filter { known.add(it.id) }.mapNotNull { phonesOf(it.type) }.firstOrNull { on(it) } ?: return
                if (PlaybackService.alive) scope.launch { goOn(new) } else PlaybackService.start(ctx, new)
            }
            override fun onAudioDevicesRemoved(removed: Array<AudioDeviceInfo>) { removed.forEach { known -= it.id } }
        }, Handler(Looper.getMainLooper()))
    }

    /** Waits for the sound to be routed to the headphones, then goes on with the last queue. False when it did not. */
    suspend fun goOn(p: Phones): Boolean {
        var left = 10_000L
        while (!connected(p)) { if (left <= 0) return false; delay(200); left -= 200 }
        delay(if (p == Phones.WIRED) 350 else 900)   // the first notes would be lost while the output opens
        if (hub.ui.value.playing) return true
        if (!connected(p) || !mayStart(on(p), hub.ui.value.playing, am.mode != AudioManager.MODE_NORMAL, am.isMusicActive) || !hub.restoreLast()) return false
        hub.play()
        return true
    }
}

/** Bluetooth audio connected, also with the app closed (needs the "nearby devices" permission on Android 12+). */
class HeadsetReceiver : BroadcastReceiver() {
    override fun onReceive(ctx: Context, intent: Intent) {
        if (intent.action != BluetoothA2dp.ACTION_CONNECTION_STATE_CHANGED || intent.getIntExtra(BluetoothProfile.EXTRA_STATE, -1) != BluetoothProfile.STATE_CONNECTED) return
        val app = App.instance
        if (app.headset.bluetooth && !app.hub.ui.value.playing) PlaybackService.start(ctx, Phones.BLUETOOTH)
        else Log.d("RizeTune", "headset: nothing to do")
    }
}
