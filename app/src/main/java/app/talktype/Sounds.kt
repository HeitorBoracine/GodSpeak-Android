package app.talktype

import android.media.AudioAttributes
import android.media.AudioFormat
import android.media.AudioTrack
import kotlin.math.PI
import kotlin.math.sin

/** Sons curtos de início e fim da gravação, gerados na hora (sem arquivos de áudio). */
object SoundFx {
    private const val RATE = 44100
    /** Duração de cada nota, em ms. */
    private const val NOTE_MS = 70
    /** O fim da gravação toca depois de parar o microfone, então não entra no áudio. */
    private const val PREVIEW_GAP_MS = 450L

    /** Início sobe (grave -> agudo) e fim desce, para dar para distinguir sem olhar. */
    private fun tone(start: Boolean): ShortArray {
        val notes = if (start) doubleArrayOf(660.0, 880.0) else doubleArrayOf(880.0, 660.0)
        val per = RATE * NOTE_MS / 1000
        val out = ShortArray(per * notes.size)
        val fade = RATE * 8 / 1000 // 8 ms de entrada e saída para não estalar
        for ((n, f) in notes.withIndex()) {
            for (i in 0 until per) {
                val edge = minOf(i, per - 1 - i)
                val env = if (edge < fade) edge / fade.toFloat() else 1f
                out[n * per + i] = (sin(2 * PI * f * i / RATE) * 0.6 * env * Short.MAX_VALUE).toInt().toShort()
            }
        }
        return out
    }

    /** Toca o som de início ([start]) ou de fim, se os sons estiverem ligados nas configurações. */
    fun play(start: Boolean) {
        if (Prefs.soundOn) play(start, Prefs.soundVolume)
    }

    /** Toca o som com o volume dado (0 a 100), sem olhar se estão ligados. Roda em outra thread. */
    fun play(start: Boolean, volumePercent: Int) {
        val v = volumePercent.coerceIn(0, 100) / 100f
        if (v <= 0f) return
        Thread {
            runCatching {
                val pcm = tone(start)
                val track = AudioTrack.Builder()
                    .setAudioAttributes(
                        AudioAttributes.Builder()
                            .setUsage(AudioAttributes.USAGE_MEDIA)
                            .setContentType(AudioAttributes.CONTENT_TYPE_SONIFICATION)
                            .build(),
                    )
                    .setAudioFormat(
                        AudioFormat.Builder()
                            .setSampleRate(RATE)
                            .setEncoding(AudioFormat.ENCODING_PCM_16BIT)
                            .setChannelMask(AudioFormat.CHANNEL_OUT_MONO)
                            .build(),
                    )
                    .setBufferSizeInBytes(pcm.size * 2)
                    .setTransferMode(AudioTrack.MODE_STATIC)
                    .build()
                track.write(pcm, 0, pcm.size)
                // Curva quadrática: o controle fica mais natural para o ouvido do que um ganho linear.
                track.setVolume(v * v)
                track.play()
                Thread.sleep(pcm.size * 1000L / RATE + 60)
                track.release()
            }
        }.apply { isDaemon = true }.start()
    }

    /** Teste nas configurações: toca o início e, em seguida, o fim. */
    fun preview(volumePercent: Int) {
        play(true, volumePercent)
        Thread {
            runCatching { Thread.sleep(PREVIEW_GAP_MS) }
            play(false, volumePercent)
        }.apply { isDaemon = true }.start()
    }
}
