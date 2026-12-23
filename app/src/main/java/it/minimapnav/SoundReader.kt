package it.minimapnav

import android.media.AudioFormat
import android.media.MediaCodec
import android.media.MediaExtractor
import android.media.MediaFormat
import java.io.File
import java.io.IOException

/** Legge un file audio come numeri, per poterlo misurare. */
object SoundReader {
    private const val WAIT_US = 10_000L
    /** Nessuna frase dura tanto: oltre, il file è rotto. */
    private const val MAX_S = 30

    /** Il suono tra -1 e 1, un canale solo, e i campioni al secondo. */
    fun read(file: File): Pair<FloatArray, Int> {
        val source = MediaExtractor()
        var codec: MediaCodec? = null
        try {
            source.setDataSource(file.path)
            val track = (0 until source.trackCount).firstOrNull { source.getTrackFormat(it).getString(MediaFormat.KEY_MIME)?.startsWith("audio/") == true }
                ?: throw IOException("Nessun suono nel file")
            source.selectTrack(track)
            val format = source.getTrackFormat(track)
            val c = MediaCodec.createDecoderByType(format.getString(MediaFormat.KEY_MIME)!!).also { codec = it }
            c.configure(format, null, null, 0)
            c.start()
            var out = c.outputFormat
            var x = FloatArray(0)
            var n = 0
            var fed = false
            val info = MediaCodec.BufferInfo()
            val stop = System.nanoTime() + 10_000_000_000L
            while (info.flags and MediaCodec.BUFFER_FLAG_END_OF_STREAM == 0) {
                if (System.nanoTime() > stop) throw IOException("Il suono non si legge")
                if (!fed) {
                    val i = c.dequeueInputBuffer(WAIT_US)
                    if (i >= 0) {
                        val size = source.readSampleData(c.getInputBuffer(i)!!, 0)
                        fed = size < 0
                        c.queueInputBuffer(i, 0, maxOf(size, 0), if (fed) 0 else source.sampleTime, if (fed) MediaCodec.BUFFER_FLAG_END_OF_STREAM else 0)
                        source.advance()
                    }
                }
                val o = c.dequeueOutputBuffer(info, WAIT_US)
                if (o == MediaCodec.INFO_OUTPUT_FORMAT_CHANGED) out = c.outputFormat
                if (o < 0) continue
                if (out.containsKey(MediaFormat.KEY_PCM_ENCODING) && out.getInteger(MediaFormat.KEY_PCM_ENCODING) != AudioFormat.ENCODING_PCM_16BIT) {
                    throw IOException("Suono in un formato inatteso")
                }
                val channels = out.getInteger(MediaFormat.KEY_CHANNEL_COUNT)
                val pcm = c.getOutputBuffer(o)!!.apply { position(info.offset); limit(info.offset + info.size) }.slice().order(java.nio.ByteOrder.nativeOrder()).asShortBuffer()
                val more = pcm.remaining() / channels
                if (n + more > x.size) x = x.copyOf(maxOf(x.size * 2, n + more))
                for (k in 0 until more) x[n + k] = pcm.get(k * channels) / 32_768f
                n += more
                c.releaseOutputBuffer(o, false)
                if (n > MAX_S * out.getInteger(MediaFormat.KEY_SAMPLE_RATE)) throw IOException("Suono troppo lungo")
            }
            return x.copyOf(n) to out.getInteger(MediaFormat.KEY_SAMPLE_RATE)
        } catch (e: IllegalStateException) {
            throw IOException("Il suono non si legge", e)
        } finally {
            codec?.release()
            source.release()
        }
    }
}
