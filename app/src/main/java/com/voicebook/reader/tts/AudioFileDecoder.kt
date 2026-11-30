package com.voicebook.reader.tts

import android.content.Context
import android.media.AudioFormat
import android.media.MediaCodec
import android.media.MediaExtractor
import android.media.MediaFormat
import android.net.Uri
import java.nio.ByteOrder

/**
 * Decodes an audio file the user picked (MP3, AAC/M4A, OGG/Opus, FLAC, WAV — whatever the phone's
 * decoders handle) to stereo float PCM, keeping at most [maxSeconds].
 */
object AudioFileDecoder {

    class Audio(val left: FloatArray, val right: FloatArray, val sampleRate: Int)

    fun decode(context: Context, uri: Uri, maxSeconds: Float): Audio {
        val extractor = MediaExtractor()
        try {
            extractor.setDataSource(context, uri, null)
            val track = (0 until extractor.trackCount).firstOrNull {
                extractor.getTrackFormat(it).getString(MediaFormat.KEY_MIME)?.startsWith("audio/") == true
            } ?: throw IllegalStateException("No audio found in that file")
            extractor.selectTrack(track)
            val format = extractor.getTrackFormat(track)
            val mime = format.getString(MediaFormat.KEY_MIME)!!
            var rate = format.getInteger(MediaFormat.KEY_SAMPLE_RATE)
            var channels = format.getInteger(MediaFormat.KEY_CHANNEL_COUNT)
            var pcmFloat = false

            val codec = MediaCodec.createDecoderByType(mime)
            val left = FloatArrayBuilder(); val right = FloatArrayBuilder()
            try {
                codec.configure(format, null, null, 0)
                codec.start()
                val info = MediaCodec.BufferInfo()
                var inputDone = false
                var outputDone = false
                var maxFrames = (maxSeconds * rate).toInt()
                while (!outputDone && left.size < maxFrames) {
                    if (!inputDone) {
                        val inIndex = codec.dequeueInputBuffer(10_000)
                        if (inIndex >= 0) {
                            val buf = codec.getInputBuffer(inIndex)!!
                            val n = extractor.readSampleData(buf, 0)
                            if (n < 0) {
                                codec.queueInputBuffer(inIndex, 0, 0, 0, MediaCodec.BUFFER_FLAG_END_OF_STREAM)
                                inputDone = true
                            } else {
                                codec.queueInputBuffer(inIndex, 0, n, extractor.sampleTime, 0)
                                extractor.advance()
                            }
                        }
                    }
                    val outIndex = codec.dequeueOutputBuffer(info, 10_000)
                    when {
                        outIndex == MediaCodec.INFO_OUTPUT_FORMAT_CHANGED -> {
                            val f = codec.outputFormat
                            rate = f.getInteger(MediaFormat.KEY_SAMPLE_RATE)
                            channels = f.getInteger(MediaFormat.KEY_CHANNEL_COUNT)
                            pcmFloat = f.containsKey(MediaFormat.KEY_PCM_ENCODING) &&
                                f.getInteger(MediaFormat.KEY_PCM_ENCODING) == AudioFormat.ENCODING_PCM_FLOAT
                            maxFrames = (maxSeconds * rate).toInt()
                        }
                        outIndex >= 0 -> {
                            val out = codec.getOutputBuffer(outIndex)!!.order(ByteOrder.nativeOrder())
                            out.position(info.offset); out.limit(info.offset + info.size)
                            if (pcmFloat) {
                                val fb = out.asFloatBuffer()
                                while (fb.remaining() >= channels) {
                                    val l = fb.get(); val r = if (channels > 1) fb.get() else l
                                    repeat((channels - 2).coerceAtLeast(0)) { fb.get() }
                                    left.add(l); right.add(r)
                                }
                            } else {
                                val sb = out.asShortBuffer()
                                while (sb.remaining() >= channels) {
                                    val l = sb.get() / 32768f; val r = if (channels > 1) sb.get() / 32768f else l
                                    repeat((channels - 2).coerceAtLeast(0)) { sb.get() }
                                    left.add(l); right.add(r)
                                }
                            }
                            codec.releaseOutputBuffer(outIndex, false)
                            if (info.flags and MediaCodec.BUFFER_FLAG_END_OF_STREAM != 0) outputDone = true
                        }
                    }
                }
            } finally {
                runCatching { codec.stop() }
                runCatching { codec.release() }
            }
            if (left.size == 0) throw IllegalStateException("Couldn't decode that file")
            val keep = minOf(left.size, (maxSeconds * rate).toInt())
            return Audio(left.toArray(keep), right.toArray(keep), rate)
        } finally {
            extractor.release()
        }
    }

    private class FloatArrayBuilder {
        private var data = FloatArray(1 shl 16)
        var size = 0; private set
        fun add(v: Float) {
            if (size == data.size) data = data.copyOf(data.size * 2)
            data[size++] = v
        }
        fun toArray(n: Int) = data.copyOf(minOf(n, size))
    }
}
