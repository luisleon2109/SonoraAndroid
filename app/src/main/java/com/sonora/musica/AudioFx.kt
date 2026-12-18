package com.sonora.musica

import androidx.media3.common.audio.AudioProcessor.AudioFormat
import androidx.media3.common.audio.BaseAudioProcessor
import androidx.media3.common.C
import java.nio.ByteBuffer
import kotlin.math.PI
import kotlin.math.exp

/** Nivel de la voz del artista: 1 = original, 0 = lo más instrumental posible. Solo vale en el modo karaoke. */
object Vocal {
    @Volatile var level = 1f
}

/**
 * Reduce la voz con Mid-Side: la voz suele ir al centro, así que se atenúa la banda vocal del canal Mid
 * (≈220 Hz a 5 kHz) y se dejan intactos los graves del Mid y todo el canal Side.
 * Con el nivel en 1 los datos pasan idénticos, sin cambios.
 */
class VocalReducer : BaseAudioProcessor() {
    private var low = 0f      // filtro pasa-bajos ~220 Hz del Mid (graves: bombo y bajo)
    private var high = 0f     // filtro pasa-bajos ~5 kHz del Mid
    private var aLow = 0f
    private var aHigh = 0f
    private var applied = 1f  // nivel que se está aplicando; sigue al pedido suavemente para evitar chasquidos

    override fun onConfigure(inputAudioFormat: AudioFormat): AudioFormat {
        // solo estéreo de 16 bits; con otro formato queda inactivo y el audio pasa sin tocar
        if (inputAudioFormat.encoding != C.ENCODING_PCM_16BIT || inputAudioFormat.channelCount != 2) return AudioFormat.NOT_SET
        val sr = inputAudioFormat.sampleRate.toFloat()
        aLow = 1f - exp(-2f * PI.toFloat() * 220f / sr)
        aHigh = 1f - exp(-2f * PI.toFloat() * 5000f / sr)
        return inputAudioFormat
    }

    override fun onFlush() { low = 0f; high = 0f }

    override fun queueInput(inputBuffer: ByteBuffer) {
        val size = inputBuffer.remaining()
        if (size == 0) return
        val out = replaceOutputBuffer(size)
        val target = Vocal.level.coerceIn(0f, 1f)
        if (target >= 0.999f && applied >= 0.999f) { // original: copia directa
            out.put(inputBuffer)
            out.flip()
            return
        }
        val src = inputBuffer
        while (src.remaining() >= 4) {
            applied += (target - applied) * 0.0008f
            val l = src.short.toFloat()
            val r = src.short.toFloat()
            val mid = (l + r) * 0.5f
            val side = (l - r) * 0.5f
            low += aLow * (mid - low)
            high += aHigh * (mid - high)
            val band = high - low // banda vocal del Mid
            val midOut = mid - (1f - applied) * band
            out.putShort((midOut + side).coerceIn(-32768f, 32767f).toInt().toShort())
            out.putShort((midOut - side).coerceIn(-32768f, 32767f).toInt().toShort())
        }
        out.flip()
    }
}
