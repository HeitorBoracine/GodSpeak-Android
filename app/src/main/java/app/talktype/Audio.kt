package app.talktype

import android.annotation.SuppressLint
import android.content.Context
import android.media.AudioAttributes
import android.media.AudioDeviceInfo
import android.media.AudioFocusRequest
import android.media.AudioFormat
import android.media.AudioManager
import android.media.AudioRecord
import android.media.MediaRecorder
import java.io.ByteArrayOutputStream
import java.nio.ByteBuffer
import java.nio.ByteOrder
import kotlin.math.min
import kotlin.math.sqrt

const val SAMPLE_RATE = 16000

/** Captures 16 kHz mono PCM from the microphone into memory. */
class AudioRecorder {
    private var record: AudioRecord? = null
    private var thread: Thread? = null
    private val chunks = ArrayList<ShortArray>()
    @Volatile private var running = false

    val isRecording get() = running

    /** True se o microfone pedido não abriu e a gravação caiu no microfone padrão do celular. */
    @Volatile var fellBack = false
        private set

    /** Abre e liga o microfone ([device] null = o padrão do celular). Devolve null se não deu certo. */
    @SuppressLint("MissingPermission") // caller checks RECORD_AUDIO
    private fun open(device: AudioDeviceInfo?): AudioRecord? {
        val minBuf = AudioRecord.getMinBufferSize(SAMPLE_RATE, AudioFormat.CHANNEL_IN_MONO, AudioFormat.ENCODING_PCM_16BIT)
        if (minBuf <= 0) return null
        // Microfone de fone Bluetooth só é roteado pela fonte "comunicação de voz".
        val source = if (device != null && Mics.isBluetooth(device)) MediaRecorder.AudioSource.VOICE_COMMUNICATION
        else MediaRecorder.AudioSource.VOICE_RECOGNITION
        val rec = try {
            AudioRecord(
                source, SAMPLE_RATE,
                AudioFormat.CHANNEL_IN_MONO, AudioFormat.ENCODING_PCM_16BIT, maxOf(minBuf, SAMPLE_RATE),
            )
        } catch (e: Exception) {
            return null
        }
        if (rec.state != AudioRecord.STATE_INITIALIZED) {
            rec.release()
            return null
        }
        if (device != null && !rec.setPreferredDevice(device)) {
            rec.release()
            return null
        }
        try {
            rec.startRecording()
        } catch (e: Exception) {
            rec.release()
            return null
        }
        if (rec.recordingState != AudioRecord.RECORDSTATE_RECORDING) {
            rec.release()
            return null
        }
        return rec
    }

    /**
     * Starts capturing. [onLevel] gets a 0..1 loudness value per buffer (called off the main thread).
     * Se [device] não abrir, grava com o microfone padrão do celular ([fellBack]).
     */
    fun start(maxSeconds: Int, onLevel: (Float) -> Unit, onLimit: () -> Unit, device: AudioDeviceInfo? = null): Boolean {
        if (running) return true
        fellBack = false
        val rec = open(device) ?: (if (device != null) open(null)?.also { fellBack = true } else null) ?: return false
        synchronized(chunks) { chunks.clear() }
        record = rec
        running = true
        thread = Thread({
            val buf = ShortArray(SAMPLE_RATE / 20) // 50 ms
            var total = 0L
            while (running) {
                val n = rec.read(buf, 0, buf.size)
                if (n <= 0) continue
                synchronized(chunks) { chunks.add(buf.copyOf(n)) }
                var sum = 0.0
                for (i in 0 until n) sum += buf[i].toDouble() * buf[i]
                onLevel(min(1f, (sqrt(sum / n) / 6000.0).toFloat()))
                total += n
                if (total >= maxSeconds.toLong() * SAMPLE_RATE) {
                    onLimit()
                    break
                }
            }
        }, "godspeak-rec").also { it.start() }
        return true
    }

    /** Stops capturing and returns everything recorded since [start]. */
    @Synchronized
    fun stop(): ShortArray {
        running = false
        thread?.join(1000)
        thread = null
        record?.let {
            runCatching { it.stop() }
            it.release()
        }
        record = null
        synchronized(chunks) {
            val out = ShortArray(chunks.sumOf { it.size })
            var pos = 0
            for (c in chunks) {
                c.copyInto(out, pos)
                pos += c.size
            }
            chunks.clear()
            return out
        }
    }
}

/**
 * Pausa a música e os vídeos enquanto grava: pede o foco de áudio e os players que respeitam isso
 * pausam sozinhos. Soltar o foco faz eles voltarem.
 */
object MusicPause {
    private var request: AudioFocusRequest? = null

    fun hold(ctx: Context) {
        if (!Prefs.pauseMusic || request != null) return
        runCatching {
            val am = ctx.getSystemService(AudioManager::class.java)
            // Só pausa se algo está tocando de verdade. Pedir o foco com tudo parado faz o player
            // "retomar" quando o foco volta, e aí o áudio que você tinha pausado toca sozinho.
            if (!am.isMusicActive) return
            val r = AudioFocusRequest.Builder(AudioManager.AUDIOFOCUS_GAIN_TRANSIENT_EXCLUSIVE)
                .setAudioAttributes(
                    AudioAttributes.Builder()
                        .setUsage(AudioAttributes.USAGE_MEDIA)
                        .setContentType(AudioAttributes.CONTENT_TYPE_SPEECH)
                        .build(),
                )
                .setOnAudioFocusChangeListener { }
                .build()
            if (am.requestAudioFocus(r) == AudioManager.AUDIOFOCUS_REQUEST_GRANTED) request = r
        }
    }

    fun release(ctx: Context) {
        val r = request ?: return
        request = null
        runCatching { ctx.getSystemService(AudioManager::class.java).abandonAudioFocusRequest(r) }
    }
}

object Pcm {
    fun toFloats(pcm: ShortArray) = FloatArray(pcm.size) { pcm[it] / 32768f }

    fun toWav(pcm: ShortArray): ByteArray {
        val dataLen = pcm.size * 2
        val bb = ByteBuffer.allocate(44).order(ByteOrder.LITTLE_ENDIAN)
        bb.put("RIFF".toByteArray()).putInt(36 + dataLen).put("WAVE".toByteArray())
        bb.put("fmt ".toByteArray()).putInt(16).putShort(1).putShort(1)
        bb.putInt(SAMPLE_RATE).putInt(SAMPLE_RATE * 2).putShort(2).putShort(16)
        bb.put("data".toByteArray()).putInt(dataLen)
        val out = ByteArrayOutputStream(44 + dataLen)
        out.write(bb.array())
        val body = ByteBuffer.allocate(dataLen).order(ByteOrder.LITTLE_ENDIAN)
        body.asShortBuffer().put(pcm)
        out.write(body.array())
        return out.toByteArray()
    }

    /**
     * Splits long audio into pieces of at most [maxSeconds], cutting at the quietest moment in the
     * last few seconds of each piece so words are not chopped in half. Whisper only sees 30 s at a time.
     */
    fun split(samples: FloatArray, maxSeconds: Int = 28, searchSeconds: Int = 8): List<FloatArray> {
        val max = maxSeconds * SAMPLE_RATE
        if (samples.size <= max) return listOf(samples)
        val frame = SAMPLE_RATE / 10
        val out = ArrayList<FloatArray>()
        var start = 0
        while (samples.size - start > max) {
            val from = start + max - searchSeconds * SAMPLE_RATE
            var best = start + max - frame
            var bestEnergy = Float.MAX_VALUE
            var i = from
            while (i + frame <= start + max) {
                var e = 0f
                for (j in i until i + frame) e += samples[j] * samples[j]
                if (e < bestEnergy) {
                    bestEnergy = e
                    best = i
                }
                i += frame
            }
            val cut = best + frame / 2
            out.add(samples.copyOfRange(start, cut))
            start = cut
        }
        out.add(samples.copyOfRange(start, samples.size))
        return out
    }
}
