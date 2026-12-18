package com.procam.camera

import android.app.NotificationManager
import android.content.Context
import android.media.AudioAttributes
import android.media.AudioFormat
import android.media.AudioManager
import android.media.AudioTrack
import android.media.MediaActionSound
import android.os.Build
import kotlin.math.PI
import kotlin.math.exp
import kotlin.math.sin
import kotlin.random.Random

/**
 * Shutter click that respects silence.
 *
 * MediaActionSound plays with "audibility enforced": it is heard even in silent mode. ProCam only
 * uses it where the law requires a shutter sound (the system says so through
 * mustPlayShutterSound). Everywhere else it plays its own click as an ordinary system sound and
 * stays quiet in silent or vibrate mode, in Do Not Disturb, or with the system volume at zero.
 */
class ShutterSound(context: Context) {

    private val audio = context.getSystemService(AudioManager::class.java)
    private val notifications = context.getSystemService(NotificationManager::class.java)

    /** True where regulations make the shutter sound mandatory. */
    val forced: Boolean = Build.VERSION.SDK_INT >= 33 && MediaActionSound.mustPlayShutterSound()

    private val enforced: MediaActionSound? =
        if (forced) MediaActionSound().apply { load(MediaActionSound.SHUTTER_CLICK) } else null

    private val track: AudioTrack? = if (forced) null else runCatching { buildTrack() }.getOrNull()

    fun play(enabled: Boolean) {
        if (forced) {
            enforced?.play(MediaActionSound.SHUTTER_CLICK)
            return
        }
        if (!enabled || isSilenced()) return
        val t = track ?: return
        runCatching {
            if (t.playState == AudioTrack.PLAYSTATE_PLAYING) t.stop()
            t.reloadStaticData()
            t.play()
        }
    }

    private fun isSilenced(): Boolean {
        val a = audio ?: return true
        if (a.ringerMode != AudioManager.RINGER_MODE_NORMAL) return true
        if (a.getStreamVolume(AudioManager.STREAM_SYSTEM) == 0) return true
        // Some phones implement their silent switch with Do Not Disturb, leaving the ringer "normal".
        val filter = notifications?.currentInterruptionFilter ?: NotificationManager.INTERRUPTION_FILTER_ALL
        return filter != NotificationManager.INTERRUPTION_FILTER_ALL &&
            filter != NotificationManager.INTERRUPTION_FILTER_UNKNOWN
    }

    fun release() {
        runCatching { track?.release() }
        enforced?.release()
    }

    private fun buildTrack(): AudioTrack {
        val samples = clickSamples(SAMPLE_RATE)
        val t = AudioTrack.Builder()
            .setAudioAttributes(
                AudioAttributes.Builder()
                    .setUsage(AudioAttributes.USAGE_ASSISTANCE_SONIFICATION)
                    .setContentType(AudioAttributes.CONTENT_TYPE_SONIFICATION)
                    .build(),
            )
            .setAudioFormat(
                AudioFormat.Builder()
                    .setSampleRate(SAMPLE_RATE)
                    .setEncoding(AudioFormat.ENCODING_PCM_16BIT)
                    .setChannelMask(AudioFormat.CHANNEL_OUT_MONO)
                    .build(),
            )
            .setTransferMode(AudioTrack.MODE_STATIC)
            .setBufferSizeInBytes(samples.size * 2)
            .build()
        t.write(samples, 0, samples.size)
        return t
    }

    companion object {
        private const val SAMPLE_RATE = 48_000

        /**
         * A mechanical shutter: the first curtain (a bright tick and a low thump), then the second
         * curtain 55 ms later, a little softer. About 130 ms in all.
         */
        fun clickSamples(rate: Int): ShortArray {
            val n = (rate * 0.13).toInt()
            val out = ShortArray(n)
            val rnd = Random(7)
            var lp = 0.0
            fun burst(start: Double, gain: Double, i: Int): Double {
                val t = i.toDouble() / rate - start
                if (t < 0) return 0.0
                lp += 0.35 * (rnd.nextDouble(-1.0, 1.0) - lp)
                val tick = lp * exp(-t / 0.004)
                val thump = sin(2 * PI * 160 * t) * exp(-t / 0.012)
                return gain * (0.75 * tick + 0.5 * thump)
            }
            for (i in 0 until n) {
                val v = burst(0.0, 0.9, i) + burst(0.055, 0.6, i)
                out[i] = (v.coerceIn(-1.0, 1.0) * 0.6 * Short.MAX_VALUE).toInt().toShort()
            }
            return out
        }
    }
}
