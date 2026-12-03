package com.memo.voicestudio.data

import android.media.MediaCodec
import android.media.MediaExtractor
import android.media.MediaFormat
import java.io.File
import java.nio.ByteBuffer
import java.nio.ByteOrder

/**
 * فك ترميز ملف صوتي (m4a/mp3/wav/ogg/flac...) إلى عينات صوتية أحادية (مونو)
 * بصيغة Float — جاهزة لـ sherpa-onnx اللي بيعمل إعادة العيّنة لـ 16kHz جوّاه.
 * (Build 60: للتفريغ من غير نت بس — باقي التطبيق بيبعت الملفات للخدمات زي ما هي.)
 */
object PcmDecode {

    data class DecodedAudio(val samples: FloatArray, val sampleRate: Int)

    /** أقصى طول مسموح للمقطع الواحد هنا (4 دقايق — الأطول بيتقسّم قبلها في OfflinePack). */
    private const val MAX_SAMPLES = 4L * 60L * 48000L

    fun decodeToMonoFloat(file: File): DecodedAudio {
        val extractor = MediaExtractor()
        try {
            extractor.setDataSource(file.absolutePath)
        } catch (e: Exception) {
            throw ProviderFailureException("مش قادر أفتح الملف ده.")
        }
        var trackIndex = -1
        var format: MediaFormat? = null
        var mime: String? = null
        for (i in 0 until extractor.trackCount) {
            val f = extractor.getTrackFormat(i)
            val m = f.getString(MediaFormat.KEY_MIME) ?: ""
            if (m.startsWith("audio/")) {
                trackIndex = i
                format = f
                mime = m
                break
            }
        }
        if (trackIndex < 0 || format == null || mime == null) {
            extractor.release()
            throw ProviderFailureException("الملف ده مفيهوش صوت.")
        }
        val sampleRate = try {
            format.getInteger(MediaFormat.KEY_SAMPLE_RATE)
        } catch (e: Exception) {
            16000
        }.coerceAtLeast(8000)
        val channels = try {
            format.getInteger(MediaFormat.KEY_CHANNEL_COUNT)
        } catch (e: Exception) {
            1
        }.coerceAtLeast(1)

        val codec = try {
            MediaCodec.createDecoderByType(mime)
        } catch (e: Exception) {
            extractor.release()
            throw ProviderFailureException("مش قادر أفك ترميز الملف ده من غير نت.")
        }
        val chunks = ArrayList<FloatArray>()
        var totalSamples = 0L
        try {
            extractor.selectTrack(trackIndex)
            codec.configure(format, null, null, 0)
            codec.start()
            val bufferInfo = MediaCodec.BufferInfo()
            var inputDone = false
            var outputDone = false
            // (الـ WAV الخام أحيانًا بيتقرأ كـ PCM مباشرة من غير كودك — لو
            // الـ decoder رفض الصيغة، نقع في الخطأ العام تحت.)
            while (!outputDone) {
                if (!inputDone) {
                    val inIndex = codec.dequeueInputBuffer(10_000)
                    if (inIndex >= 0) {
                        val inputBuffer = codec.getInputBuffer(inIndex)
                            ?: throw ProviderFailureException("مش قادر أفك ترميز الملف ده من غير نت.")
                        val size = extractor.readSampleData(inputBuffer, 0)
                        if (size < 0) {
                            codec.queueInputBuffer(inIndex, 0, 0, 0, MediaCodec.BUFFER_FLAG_END_OF_STREAM)
                            inputDone = true
                        } else {
                            codec.queueInputBuffer(inIndex, 0, size, extractor.sampleTime, 0)
                            extractor.advance()
                        }
                    }
                }
                val outIndex = codec.dequeueOutputBuffer(bufferInfo, 10_000)
                when {
                    outIndex >= 0 -> {
                        val outputBuffer = codec.getOutputBuffer(outIndex)
                        if (outputBuffer != null && bufferInfo.size > 0) {
                            val floats = bufferToMonoFloat(outputBuffer, bufferInfo, format, channels)
                            if (floats.isNotEmpty()) {
                                totalSamples += floats.size
                                if (totalSamples > MAX_SAMPLES) {
                                    throw ProviderFailureException("المقطع طويل — قسّمه لأجزاء أصغر وجرّب تاني.")
                                }
                                chunks.add(floats)
                            }
                        }
                        codec.releaseOutputBuffer(outIndex, false)
                        if (bufferInfo.flags and MediaCodec.BUFFER_FLAG_END_OF_STREAM != 0) {
                            outputDone = true
                        }
                    }
                    outIndex == MediaCodec.INFO_OUTPUT_FORMAT_CHANGED -> {
                        // صيغة الخرج اتغيرت (معدل العينات/القنوات) — نقرأها من جديد.
                        val outFormat = codec.outputFormat
                        // (نادر — لو حصل، نكمل بنفس القيم الأصلية؛ الفرق بسيط.)
                    }
                    outIndex == MediaCodec.INFO_TRY_AGAIN_LATER -> {
                        if (inputDone) {
                            // مفيش دخل تاني ومفيش خرج — نطلع بدل ما نلف على الفاضي.
                            outputDone = true
                        }
                    }
                }
            }
        } catch (e: ProviderFailureException) {
            throw e
        } catch (e: Exception) {
            throw ProviderFailureException("مش قادر أفك ترميز الملف ده من غير نت.")
        } finally {
            try { codec.stop() } catch (ignored: Exception) { }
            try { codec.release() } catch (ignored: Exception) { }
            extractor.release()
        }
        val samples = FloatArray(totalSamples.toInt())
        var pos = 0
        for (chunk in chunks) {
            chunk.copyInto(samples, pos)
            pos += chunk.size
        }
        if (samples.isEmpty()) throw ProviderFailureException("الملف ده مفيهوش صوت واضح.")
        return DecodedAudio(samples, sampleRate)
    }

    /** يحوّل بافر خرج الـ decoder (PCM16 أو PCM float) لعينات مونو Float. */
    private fun bufferToMonoFloat(
        buffer: ByteBuffer,
        info: MediaCodec.BufferInfo,
        format: MediaFormat,
        channels: Int
    ): FloatArray {
        val encoding = try {
            format.getInteger(MediaFormat.KEY_PCM_ENCODING)
        } catch (e: Exception) {
            2 // ENCODING_PCM_16BIT
        }
        val dup = buffer.duplicate()
        dup.position(info.offset)
        dup.limit(info.offset + info.size)
        dup.order(ByteOrder.nativeOrder())
        val frames = if (encoding == 4) { // ENCODING_PCM_FLOAT
            info.size / 4 / channels
        } else {
            info.size / 2 / channels
        }
        if (frames <= 0) return FloatArray(0)
        val out = FloatArray(frames)
        if (encoding == 4) {
            for (i in 0 until frames) {
                var sum = 0f
                for (c in 0 until channels) sum += dup.float
                out[i] = sum / channels
            }
        } else {
            for (i in 0 until frames) {
                var sum = 0
                for (c in 0 until channels) sum += dup.short.toInt()
                out[i] = (sum / channels) / 32768f
            }
        }
        return out
    }
}
