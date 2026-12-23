package com.motorota.assistant

import android.media.AudioAttributes
import android.media.AudioFormat
import android.media.AudioTrack
import kotlin.math.PI
import kotlin.math.min
import kotlin.math.sin

/** Sirene curta e baixa ao entrar em área de risco: o som sobe e desce duas vezes, por cima da música sem pausá-la. */
object Siren {
    private const val RATE = 22_050
    private const val SECONDS = 1.3

    private val pcm: ShortArray by lazy {
        val n = (RATE * SECONDS).toInt()
        var phase = 0.0
        ShortArray(n) { i ->
            val t = i / RATE.toDouble()
            phase += 2 * PI * (760 + 190 * sin(2 * PI * t * 2 / SECONDS - PI / 2)) / RATE
            val fade = min(1.0, min(t, SECONDS - t) / 0.12)
            (sin(phase) * 0.22 * fade * Short.MAX_VALUE).toInt().toShort()
        }
    }

    /** bloqueia enquanto toca: chamar fora da tela (Dispatchers.IO) */
    fun play() {
        val track = AudioTrack.Builder()
            .setAudioAttributes(
                AudioAttributes.Builder().setUsage(AudioAttributes.USAGE_ASSISTANCE_NAVIGATION_GUIDANCE)
                    .setContentType(AudioAttributes.CONTENT_TYPE_SONIFICATION).build(),
            )
            .setAudioFormat(
                AudioFormat.Builder().setSampleRate(RATE).setChannelMask(AudioFormat.CHANNEL_OUT_MONO)
                    .setEncoding(AudioFormat.ENCODING_PCM_16BIT).build(),
            )
            .setBufferSizeInBytes(pcm.size * 2)
            .setTransferMode(AudioTrack.MODE_STATIC)
            .build()
        try {
            track.write(pcm, 0, pcm.size)
            track.play()
            Thread.sleep((SECONDS * 1000).toLong() + 100)
        } finally {
            track.release()
        }
    }
}
