package com.voicebook.reader.tts

import android.content.Context
import android.media.AudioFormat
import android.media.MediaCodec
import android.media.MediaExtractor
import android.media.MediaFormat
import android.net.Uri
import android.provider.DocumentsContract
import java.io.DataOutputStream
import java.io.File
import java.nio.ByteBuffer
import java.nio.ByteOrder

data class CustomVoice(val code: String, val name: String, val uri: Uri, val size: Long)

/**
 * Voice-cloning samples from a folder the user picks (Storage Access Framework tree URI).
 * Any audio Android can decode works (wav, mp3, m4a/aac, ogg, opus, flac). Each sample is decoded,
 * mixed to mono, resampled to 24 kHz and trimmed to [MAX_SECONDS] before Chatterbox sees it.
 */
object CustomVoiceLibrary {
    const val CODE_PREFIX = "custom:"
    private const val SAMPLE_RATE = 24_000
    private const val MAX_SECONDS = 10
    private val AUDIO_EXTENSIONS = setOf("wav", "mp3", "m4a", "aac", "ogg", "oga", "opus", "flac", "3gp", "amr")

    fun isCustom(code: String) = code.startsWith(CODE_PREFIX)
    fun displayName(code: String) = code.removePrefix(CODE_PREFIX).substringBeforeLast('.')

    /** Lists audio files directly inside the folder, sorted by name. */
    fun list(context: Context, treeUri: Uri): List<CustomVoice> {
        val docId = DocumentsContract.getTreeDocumentId(treeUri)
        val children = DocumentsContract.buildChildDocumentsUriUsingTree(treeUri, docId)
        val out = ArrayList<CustomVoice>()
        context.contentResolver.query(
            children,
            arrayOf(
                DocumentsContract.Document.COLUMN_DOCUMENT_ID,
                DocumentsContract.Document.COLUMN_DISPLAY_NAME,
                DocumentsContract.Document.COLUMN_MIME_TYPE,
                DocumentsContract.Document.COLUMN_SIZE
            ),
            null, null, null
        )?.use { c ->
            while (c.moveToNext()) {
                val id = c.getString(0) ?: continue
                val name = c.getString(1) ?: continue
                val mime = c.getString(2) ?: ""
                val size = if (c.isNull(3)) 0L else c.getLong(3)
                val ext = name.substringAfterLast('.', "").lowercase()
                if (mime.startsWith("audio/") || ext in AUDIO_EXTENSIONS) {
                    out.add(
                        CustomVoice(
                            code = CODE_PREFIX + name,
                            name = name.substringBeforeLast('.'),
                            uri = DocumentsContract.buildDocumentUriUsingTree(treeUri, id),
                            size = size
                        )
                    )
                }
            }
        }
        return out.sortedBy { it.name.lowercase() }
    }

    /** Decodes [source] and writes a 24 kHz mono 16-bit WAV of at most [MAX_SECONDS] to [dest]. */
    fun prepareWav(context: Context, source: Uri, dest: File) {
        val pcm = decodeToMono24k(context, source)
        require(pcm.size >= SAMPLE_RATE * 2) { "Sample is shorter than 2 seconds; use 5–10 seconds of clear speech." }
        val trimmed = trimLeadingSilence(pcm).let { if (it.size > SAMPLE_RATE * MAX_SECONDS) it.copyOf(SAMPLE_RATE * MAX_SECONDS) else it }
        // Normalise quiet recordings so the encoder gets a healthy level.
        val peak = trimmed.maxOf { kotlin.math.abs(it) }.coerceAtLeast(1e-4f)
        val gain = if (peak < 0.5f) (0.9f / peak).coerceAtMost(8f) else 1f
        val tmp = File(dest.parentFile, dest.name + ".tmp")
        DataOutputStream(tmp.outputStream().buffered()).use { o ->
            val dataLen = trimmed.size * 2
            fun le32(v: Int) { o.write(v and 0xFF); o.write((v shr 8) and 0xFF); o.write((v shr 16) and 0xFF); o.write((v shr 24) and 0xFF) }
            fun le16(v: Int) { o.write(v and 0xFF); o.write((v shr 8) and 0xFF) }
            o.writeBytes("RIFF"); le32(36 + dataLen); o.writeBytes("WAVE")
            o.writeBytes("fmt "); le32(16); le16(1); le16(1); le32(SAMPLE_RATE); le32(SAMPLE_RATE * 2); le16(2); le16(16)
            o.writeBytes("data"); le32(dataLen)
            for (s in trimmed) le16((s * gain).coerceIn(-1f, 1f).times(32767f).toInt())
        }
        if (!tmp.renameTo(dest)) { tmp.copyTo(dest, overwrite = true); tmp.delete() }
    }

    private fun trimLeadingSilence(pcm: FloatArray): FloatArray {
        val threshold = 0.01f
        val first = pcm.indexOfFirst { kotlin.math.abs(it) > threshold }
        if (first <= 0) return pcm
        val start = (first - SAMPLE_RATE / 10).coerceAtLeast(0) // keep 100 ms of lead-in
        return pcm.copyOfRange(start, pcm.size)
    }

    private fun decodeToMono24k(context: Context, source: Uri): FloatArray {
        val extractor = MediaExtractor()
        var channels = 1
        var rate = SAMPLE_RATE
        val samples = ArrayList<FloatArray>()
        var total = 0
        try {
            context.contentResolver.openFileDescriptor(source, "r")!!.use { pfd ->
                extractor.setDataSource(pfd.fileDescriptor)
            }
            val track = (0 until extractor.trackCount).firstOrNull {
                extractor.getTrackFormat(it).getString(MediaFormat.KEY_MIME)?.startsWith("audio/") == true
            } ?: throw IllegalArgumentException("No audio track found in this file.")
            extractor.selectTrack(track)
            val format = extractor.getTrackFormat(track)
            channels = format.getInteger(MediaFormat.KEY_CHANNEL_COUNT)
            rate = format.getInteger(MediaFormat.KEY_SAMPLE_RATE)
            val maxSourceSamples = rate * (MAX_SECONDS + 5) // decode a little past the limit (leading silence)
            val codec = MediaCodec.createDecoderByType(format.getString(MediaFormat.KEY_MIME)!!)
            codec.configure(format, null, null, 0)
            codec.start()
            val info = MediaCodec.BufferInfo()
            var inputDone = false
            var outputDone = false
            var pcmFloat = false
            try {
                while (!outputDone && total < maxSourceSamples) {
                    if (!inputDone) {
                        val inIdx = codec.dequeueInputBuffer(10_000)
                        if (inIdx >= 0) {
                            val buf = codec.getInputBuffer(inIdx)!!
                            val n = extractor.readSampleData(buf, 0)
                            if (n < 0) {
                                codec.queueInputBuffer(inIdx, 0, 0, 0, MediaCodec.BUFFER_FLAG_END_OF_STREAM)
                                inputDone = true
                            } else {
                                codec.queueInputBuffer(inIdx, 0, n, extractor.sampleTime, 0)
                                extractor.advance()
                            }
                        }
                    }
                    val outIdx = codec.dequeueOutputBuffer(info, 10_000)
                    when {
                        outIdx == MediaCodec.INFO_OUTPUT_FORMAT_CHANGED -> {
                            val of = codec.outputFormat
                            channels = of.getInteger(MediaFormat.KEY_CHANNEL_COUNT)
                            rate = of.getInteger(MediaFormat.KEY_SAMPLE_RATE)
                            pcmFloat = of.containsKey(MediaFormat.KEY_PCM_ENCODING) &&
                                of.getInteger(MediaFormat.KEY_PCM_ENCODING) == AudioFormat.ENCODING_PCM_FLOAT
                        }
                        outIdx >= 0 -> {
                            val out = codec.getOutputBuffer(outIdx)!!.order(ByteOrder.nativeOrder())
                            out.position(info.offset); out.limit(info.offset + info.size)
                            val frames = if (pcmFloat) info.size / 4 / channels else info.size / 2 / channels
                            val mono = FloatArray(frames)
                            for (f in 0 until frames) {
                                var acc = 0f
                                for (c in 0 until channels) acc += if (pcmFloat) out.float else out.short / 32768f
                                mono[f] = acc / channels
                            }
                            samples.add(mono); total += frames
                            codec.releaseOutputBuffer(outIdx, false)
                            if (info.flags and MediaCodec.BUFFER_FLAG_END_OF_STREAM != 0) outputDone = true
                        }
                    }
                }
            } finally {
                runCatching { codec.stop() }
                codec.release()
            }
        } finally {
            extractor.release()
        }
        val src = FloatArray(total)
        var off = 0
        for (s in samples) { s.copyInto(src, off); off += s.size }
        if (rate == SAMPLE_RATE || src.isEmpty()) return src
        val outLen = (src.size.toLong() * SAMPLE_RATE / rate).toInt()
        return FloatArray(outLen) { i ->
            val pos = i.toDouble() * rate / SAMPLE_RATE
            val i0 = pos.toInt().coerceAtMost(src.size - 1)
            val i1 = (i0 + 1).coerceAtMost(src.size - 1)
            val frac = (pos - i0).toFloat()
            src[i0] * (1 - frac) + src[i1] * frac
        }
    }
}
