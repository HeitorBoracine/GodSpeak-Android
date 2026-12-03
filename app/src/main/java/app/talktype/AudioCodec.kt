package app.talktype

import android.content.Context
import android.media.MediaCodec
import android.media.MediaCodecInfo
import android.media.MediaExtractor
import android.media.MediaFormat
import android.media.MediaMuxer
import android.net.Uri
import android.os.ParcelFileDescriptor
import java.io.BufferedOutputStream
import java.io.File
import java.io.FileOutputStream
import java.io.IOException
import java.io.RandomAccessFile
import java.nio.ByteBuffer
import java.nio.ByteOrder
import kotlin.math.floor
import kotlin.math.roundToInt

/** Lançada quando o usuário cancela uma conversão no meio. */
class CancelledException : IOException("cancelado")

/**
 * Conversões de áudio: PCM 16 kHz mono <-> arquivos. Guarda ditados em .m4a (AAC, pequeno e toca em
 * qualquer lugar) e lê qualquer áudio ou vídeo que o Android saiba abrir.
 */
object AudioCodec {
    private const val AAC = MediaFormat.MIMETYPE_AUDIO_AAC
    private const val TIMEOUT_US = 10_000L

    /** Grava [pcm] (16 kHz mono) em [out] como AAC dentro de um .m4a. */
    fun encodeM4a(pcm: ShortArray, out: File) {
        val format = MediaFormat.createAudioFormat(AAC, SAMPLE_RATE, 1).apply {
            setInteger(MediaFormat.KEY_AAC_PROFILE, MediaCodecInfo.CodecProfileLevel.AACObjectLC)
            setInteger(MediaFormat.KEY_BIT_RATE, 32_000)
            setInteger(MediaFormat.KEY_MAX_INPUT_SIZE, 16_384)
        }
        val codec = MediaCodec.createEncoderByType(AAC)
        var muxer: MediaMuxer? = null
        var muxerStarted = false
        try {
            codec.configure(format, null, null, MediaCodec.CONFIGURE_FLAG_ENCODE)
            codec.start()
            muxer = MediaMuxer(out.path, MediaMuxer.OutputFormat.MUXER_OUTPUT_MPEG_4)
            var track = -1
            val info = MediaCodec.BufferInfo()
            var pos = 0
            var inputDone = false
            var outputDone = false
            while (!outputDone) {
                if (!inputDone) {
                    val i = codec.dequeueInputBuffer(TIMEOUT_US)
                    if (i >= 0) {
                        val buf = codec.getInputBuffer(i)!!
                        buf.clear()
                        buf.order(ByteOrder.LITTLE_ENDIAN)
                        val n = minOf(buf.remaining() / 2, pcm.size - pos)
                        val pts = pos * 1_000_000L / SAMPLE_RATE
                        if (n <= 0) {
                            codec.queueInputBuffer(i, 0, 0, pts, MediaCodec.BUFFER_FLAG_END_OF_STREAM)
                            inputDone = true
                        } else {
                            buf.asShortBuffer().put(pcm, pos, n)
                            codec.queueInputBuffer(i, 0, n * 2, pts, 0)
                            pos += n
                        }
                    }
                }
                val o = codec.dequeueOutputBuffer(info, TIMEOUT_US)
                when {
                    o == MediaCodec.INFO_OUTPUT_FORMAT_CHANGED -> {
                        track = muxer.addTrack(codec.outputFormat)
                        muxer.start()
                        muxerStarted = true
                    }
                    o >= 0 -> {
                        val ob = codec.getOutputBuffer(o)!!
                        if (info.flags and MediaCodec.BUFFER_FLAG_CODEC_CONFIG != 0) info.size = 0
                        if (info.size > 0 && muxerStarted) {
                            ob.position(info.offset)
                            ob.limit(info.offset + info.size)
                            muxer.writeSampleData(track, ob, info)
                        }
                        codec.releaseOutputBuffer(o, false)
                        if (info.flags and MediaCodec.BUFFER_FLAG_END_OF_STREAM != 0) outputDone = true
                    }
                }
            }
        } finally {
            runCatching { codec.stop() }
            codec.release()
            if (muxer != null) {
                runCatching { if (muxerStarted) muxer.stop() }
                runCatching { muxer.release() }
            }
        }
    }

    /**
     * Abre o primeiro trilho de áudio de [uri] (áudio ou vídeo) e grava em [out] o PCM 16 kHz mono
     * (16 bits, little-endian). Devolve quantas amostras gravou. [progress] vai de 0 a 1.
     */
    fun decodeToFile(ctx: Context, uri: Uri, out: File, cancelled: () -> Boolean = { false }, progress: (Float) -> Unit = {}): Long {
        val extractor = MediaExtractor()
        var pfd: ParcelFileDescriptor? = null
        var codec: MediaCodec? = null
        try {
            if (uri.scheme == "file") {
                extractor.setDataSource(uri.path!!)
            } else {
                pfd = ctx.contentResolver.openFileDescriptor(uri, "r") ?: throw IOException(tr("não consegui abrir o arquivo", "could not open the file"))
                extractor.setDataSource(pfd.fileDescriptor)
            }
            var fmt: MediaFormat? = null
            for (i in 0 until extractor.trackCount) {
                val f = extractor.getTrackFormat(i)
                if (f.getString(MediaFormat.KEY_MIME)?.startsWith("audio/") == true) {
                    extractor.selectTrack(i)
                    fmt = f
                    break
                }
            }
            if (fmt == null) throw IOException(tr("o arquivo não tem áudio", "the file has no audio"))
            val durationUs = if (fmt.containsKey(MediaFormat.KEY_DURATION)) fmt.getLong(MediaFormat.KEY_DURATION) else 0L
            var rate = fmt.getInteger(MediaFormat.KEY_SAMPLE_RATE)
            var channels = fmt.getInteger(MediaFormat.KEY_CHANNEL_COUNT)
            val dec = MediaCodec.createDecoderByType(fmt.getString(MediaFormat.KEY_MIME)!!)
            codec = dec
            dec.configure(fmt, null, null, 0)
            dec.start()
            val resampler = Resampler()
            val info = MediaCodec.BufferInfo()
            var total = 0L
            var inputDone = false
            var outputDone = false
            BufferedOutputStream(FileOutputStream(out), 1 shl 16).use { os ->
                val bytes = ByteArray(1 shl 16)
                while (!outputDone) {
                    if (cancelled()) throw CancelledException()
                    if (!inputDone) {
                        val i = dec.dequeueInputBuffer(TIMEOUT_US)
                        if (i >= 0) {
                            val n = extractor.readSampleData(dec.getInputBuffer(i)!!, 0)
                            if (n < 0) {
                                dec.queueInputBuffer(i, 0, 0, 0, MediaCodec.BUFFER_FLAG_END_OF_STREAM)
                                inputDone = true
                            } else {
                                dec.queueInputBuffer(i, 0, n, extractor.sampleTime, 0)
                                extractor.advance()
                            }
                        }
                    }
                    val o = dec.dequeueOutputBuffer(info, TIMEOUT_US)
                    when {
                        o == MediaCodec.INFO_OUTPUT_FORMAT_CHANGED -> {
                            val f = dec.outputFormat
                            rate = f.getInteger(MediaFormat.KEY_SAMPLE_RATE)
                            channels = f.getInteger(MediaFormat.KEY_CHANNEL_COUNT)
                        }
                        o >= 0 -> {
                            if (info.size > 0) {
                                val ob = dec.getOutputBuffer(o)!!
                                ob.position(info.offset)
                                ob.limit(info.offset + info.size)
                                ob.order(ByteOrder.LITTLE_ENDIAN)
                                val sh = ob.asShortBuffer()
                                val frames = sh.remaining() / channels.coerceAtLeast(1)
                                val mono = ShortArray(frames)
                                val ch = channels.coerceAtLeast(1)
                                val frame = ShortArray(ch)
                                for (f in 0 until frames) {
                                    sh.get(frame)
                                    var sum = 0
                                    for (c in 0 until ch) sum += frame[c]
                                    mono[f] = (sum / ch).toShort()
                                }
                                val pcm = resampler.process(mono, rate)
                                val bb = ByteBuffer.wrap(bytes).order(ByteOrder.LITTLE_ENDIAN)
                                var p = 0
                                while (p < pcm.size) {
                                    bb.clear()
                                    val n = minOf(pcm.size - p, bytes.size / 2)
                                    for (k in 0 until n) bb.putShort(pcm[p + k])
                                    os.write(bytes, 0, n * 2)
                                    p += n
                                }
                                total += pcm.size
                                if (durationUs > 0) progress((info.presentationTimeUs.toFloat() / durationUs).coerceIn(0f, 1f))
                            }
                            dec.releaseOutputBuffer(o, false)
                            if (info.flags and MediaCodec.BUFFER_FLAG_END_OF_STREAM != 0) outputDone = true
                        }
                    }
                }
            }
            return total
        } finally {
            runCatching { codec?.stop() }
            codec?.release()
            extractor.release()
            runCatching { pfd?.close() }
        }
    }

    /** Lê o arquivo PCM inteiro (para áudios curtos, como um ditado guardado). */
    fun decodeToArray(ctx: Context, file: File, cancelled: () -> Boolean = { false }): ShortArray {
        val tmp = File(ctx.cacheDir, "decode-${System.nanoTime()}.pcm")
        try {
            val n = decodeToFile(ctx, Uri.fromFile(file), tmp, cancelled)
            return PcmFile(tmp).read(0, n.toInt())
        } finally {
            tmp.delete()
        }
    }

    /** Converte para 16 kHz mono em pedaços, com um filtro simples antes de reduzir a taxa (evita chiado). */
    private class Resampler {
        private var pos = 0.0
        private var prev = 0
        private var lowpass = IntArray(1)
        private var lowIdx = 0
        private var lowSum = 0L

        fun process(x: ShortArray, rate: Int): ShortArray {
            if (x.isEmpty()) return x
            if (rate == SAMPLE_RATE) return x
            val step = rate.toDouble() / SAMPLE_RATE
            val len = if (step >= 1.5) step.roundToInt() else 1
            if (len != lowpass.size) {
                lowpass = IntArray(len)
                lowIdx = 0
                lowSum = 0
            }
            val src = if (len == 1) x else {
                val y = ShortArray(x.size)
                for (i in x.indices) {
                    lowSum += x[i] - lowpass[lowIdx]
                    lowpass[lowIdx] = x[i].toInt()
                    lowIdx = (lowIdx + 1) % len
                    y[i] = (lowSum / len).toInt().toShort()
                }
                y
            }
            val n = src.size
            val out = ShortArray(((n - pos) / step).toInt() + 2)
            var k = 0
            while (true) {
                val i = floor(pos).toInt()
                if (i > n - 2) break
                val frac = pos - i
                val a = if (i < 0) prev else src[i].toInt()
                val b = src[i + 1].toInt()
                out[k++] = (a + (b - a) * frac).toInt().toShort()
                pos += step
            }
            pos -= n
            prev = src[n - 1].toInt()
            return out.copyOf(k)
        }
    }
}

/** Arquivo de PCM 16 kHz mono (16 bits) lido aos pedaços, para não carregar horas de áudio na memória. */
class PcmFile(private val file: File) {
    val size: Long get() = file.length() / 2

    fun read(start: Long, count: Int): ShortArray {
        val n = minOf(count.toLong(), size - start).toInt().coerceAtLeast(0)
        if (n == 0) return ShortArray(0)
        val bytes = ByteArray(n * 2)
        RandomAccessFile(file, "r").use {
            it.seek(start * 2)
            it.readFully(bytes)
        }
        val out = ShortArray(n)
        ByteBuffer.wrap(bytes).order(ByteOrder.LITTLE_ENDIAN).asShortBuffer().get(out)
        return out
    }
}
