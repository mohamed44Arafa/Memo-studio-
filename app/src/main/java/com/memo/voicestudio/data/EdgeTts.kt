package com.memo.voicestudio.data

import android.media.MediaCodec
import android.media.MediaExtractor
import android.media.MediaFormat
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.TimeoutCancellationException
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withTimeout
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.Response
import okhttp3.WebSocket
import okhttp3.WebSocketListener
import okio.ByteString
import java.io.ByteArrayOutputStream
import java.io.File
import java.security.SecureRandom
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.TimeZone
import java.util.UUID
import kotlin.coroutines.resume
import kotlin.coroutines.resumeWithException

/**
 * Edge TTS (Build 53 — تجريبي): أصوات Microsoft Edge السحابية (سلمى/شاكر المصريين)
 * من غير مفتاح ومن غير كارت — نفس خدمة Read Aloud اللي في متصفح Edge.
 * بروتوكول موثّق من مكتبة edge-tts (Python) وتم التحقق منه حيًا من الجهاز ده:
 * WebSocket على wss://speech.platform.bing.com مع توقيع Sec-MS-GEC v2
 * (منقول حرفيًا في EdgeTtsDrm — اتطابق مع 9 قيم مرجعية من المكتبة الأصلية).
 * الخدمة غير رسمية — ممكن تتغيّر أو تتقفل في أي وقت من غير إنذار،
 * فأي فشل هنا بيقع تلقائيًا على المزوّد اللي بعده في السلسلة.
 * الصوت الناتج MP3 (24kHz مونو 48kbps) بيتفك ترميزه لـ PCM 24kHz مونو
 * (نفس صيغة باقي المزودين) بـ MediaExtractor + MediaCodec — من غير أي مكتبات جديدة.
 */
class EdgeTts(
    private val http: OkHttpClient,
    private val cacheDir: File
) {
    companion object {
        const val EDGE_FEMALE_VOICE = "ar-EG-SalmaNeural"
        const val EDGE_MALE_VOICE = "ar-EG-ShakirNeural"
        private const val WSS_BASE =
            "wss://speech.platform.bing.com/consumer/speech/synthesize/readaloud/edge/v1"
        private const val USER_AGENT =
            "Mozilla/5.0 (Windows NT 10.0; Win64; x64) AppleWebKit/537.36 (KHTML, like Gecko) " +
                "Chrome/143.0.0.0 Safari/537.36 Edg/143.0.0.0"
        private const val SEC_MS_GEC_VERSION = "2-143.0.3650.75"
        private const val ORIGIN = "chrome-extension://jdiccldimpdaibmpdkjnbmckianbfold"
        /** أقصى طول لطلب SSML واحد (المكتبة بتقسّم على 4096 بايت — بناخد 4000 للأمان). */
        private const val MAX_PIECE_BYTES = 4000
        /** مهلة كل مقطع (اتصال + صوت) — بعدها بنبدّل للبديل. */
        private const val PIECE_TIMEOUT_MS = 30_000L
    }

    /** يولّد صوت لمقطع كامل — بيرجع PCM 16-bit أحادي 24kHz (نفس صيغة باقي المزودين).
     *  أي فشل بيترمي ProviderFailureException عشان السلسلة تكمّل مع البديل. */
    suspend fun speakChunk(chunk: String, gender: String): ByteArray {
        val voice = if (gender == "male") EDGE_MALE_VOICE else EDGE_FEMALE_VOICE
        val clean = removeIncompatibleCharacters(chunk)
        val pieces = splitByUtf8Bytes(escapeXml(clean), MAX_PIECE_BYTES)
        val mp3 = ByteArrayOutputStream()
        for (piece in pieces) {
            val bytes = try {
                withTimeout(PIECE_TIMEOUT_MS) { synthesizePiece(piece, voice) }
            } catch (e: TimeoutCancellationException) {
                throw ProviderFailureException("Edge TTS مردّش خلال 30 ثانية — بنكمّل مع البديل…")
            } catch (e: CancellationException) {
                throw e
            } catch (e: ProviderFailureException) {
                throw e
            } catch (e: Exception) {
                throw ProviderFailureException("Edge TTS مش شغال: ${e.message ?: ""}")
            }
            mp3.write(bytes)
        }
        if (mp3.size() == 0) throw ProviderFailureException("Edge TTS رجّع صوت فاضي")
        return try {
            withTimeout(PIECE_TIMEOUT_MS) { decodeMp3ToPcm24k(mp3.toByteArray()) }
        } catch (e: TimeoutCancellationException) {
            throw ProviderFailureException("Edge TTS اتأخر في فك الصوت — بنكمّل مع البديل…")
        } catch (e: CancellationException) {
            throw e
        } catch (e: ProviderFailureException) {
            throw e
        } catch (e: Exception) {
            throw ProviderFailureException("Edge TTS رجّع صوت مش قادر أفك ترميزه")
        }
    }

    /** طلب SSML واحد على اتصال WebSocket جديد (زي ما المكتبة بتعمل لكل جزء). */
    private suspend fun synthesizePiece(ssmlText: String, voice: String): ByteArray {
        val requestId = UUID.randomUUID().toString().replace("-", "")
        val connectionId = UUID.randomUUID().toString().replace("-", "")
        val token = EdgeTtsDrm.generateSecMsGec()
        val url = "$WSS_BASE?TrustedClientToken=${EdgeTtsDrm.TRUSTED_CLIENT_TOKEN}" +
            "&ConnectionId=$connectionId" +
            "&Sec-MS-GEC=$token&Sec-MS-GEC-Version=$SEC_MS_GEC_VERSION"
        // ملحوظة: OkHttp بيضيف Sec-WebSocket-Version لوحده — إضافته هنا يدويًا
        // بتعمل هيدر مكرر والسيرفر بيرفض الاتصال بـ HTTP 400 (اتأكدنا حيًا).
        val request = Request.Builder()
            .url(url)
            .addHeader("Pragma", "no-cache")
            .addHeader("Cache-Control", "no-cache")
            .addHeader("Origin", ORIGIN)
            .addHeader("User-Agent", USER_AGENT)
            .addHeader("Accept-Encoding", "gzip, deflate, br, zstd")
            .addHeader("Accept-Language", "en-US,en;q=0.9")
            .addHeader("Cookie", "muid=${randomMuid()};")
            .build()
        return suspendCancellableCoroutine { cont ->
            val mp3 = ByteArrayOutputStream()
            var turnEnded = false
            var audioReceived = false
            val ws = http.newWebSocket(request, object : WebSocketListener() {
                override fun onOpen(webSocket: WebSocket, response: Response) {
                    try {
                        webSocket.send(configMessage())
                        webSocket.send(ssmlMessage(requestId, voice, ssmlText))
                    } catch (e: Exception) {
                        if (cont.isActive) cont.resumeWithException(
                            ProviderFailureException("Edge TTS مش شغال: ${e.message ?: ""}")
                        )
                    }
                }

                override fun onMessage(webSocket: WebSocket, text: String) {
                    try {
                        val bytes = text.toByteArray(Charsets.UTF_8)
                        val sep = indexOfDoubleCrLf(bytes)
                        if (sep < 0) return
                        val headers = parseHeaders(bytes.copyOfRange(0, sep))
                        if (headers["Path"] == "turn.end") {
                            turnEnded = true
                            webSocket.close(1000, null)
                            if (cont.isActive) {
                                if (audioReceived) cont.resume(mp3.toByteArray())
                                else cont.resumeWithException(
                                    ProviderFailureException("Edge TTS رجّع من غير صوت")
                                )
                            }
                        }
                        // "turn.start" و"response" و"audio.metadata" — مش محتاجينهم.
                    } catch (e: Exception) {
                        if (cont.isActive) cont.resumeWithException(
                            ProviderFailureException("Edge TTS ردّ رد مش مفهوم")
                        )
                    }
                }

                override fun onMessage(webSocket: WebSocket, bytes: ByteString) {
                    try {
                        val data = bytes.toByteArray()
                        if (data.size < 2) return
                        val headerLen = ((data[0].toInt() and 0xFF) shl 8) or
                            (data[1].toInt() and 0xFF)
                        if (headerLen < 0 || 2 + headerLen > data.size) return
                        val headers = parseHeaders(data.copyOfRange(2, 2 + headerLen))
                        if (headers["Path"] != "audio") return
                        // الحمولة بتبدأ بعد الهيدر + فاصل \r\n (يعني من headerLen + 2).
                        val payload = data.copyOfRange(headerLen + 2, data.size)
                        if (payload.isEmpty()) return
                        audioReceived = true
                        mp3.write(payload)
                    } catch (e: Exception) {
                        if (cont.isActive) cont.resumeWithException(
                            ProviderFailureException("Edge TTS ردّ رد مش مفهوم")
                        )
                    }
                }

                override fun onClosing(webSocket: WebSocket, code: Int, reason: String) {
                    if (cont.isActive && !turnEnded) {
                        cont.resumeWithException(
                            if (audioReceived) ProviderFailureException("Edge TTS وقف قبل ما يكمّل الصوت")
                            else ProviderFailureException("Edge TTS قفل الاتصال قبل ما يبعت صوت")
                        )
                    }
                }

                override fun onFailure(webSocket: WebSocket, t: Throwable, response: Response?) {
                    if (cont.isActive) {
                        cont.resumeWithException(
                            if (t is CancellationException) t
                            else ProviderFailureException("Edge TTS مش شغال: ${t.message ?: "خطأ في الاتصال"}")
                        )
                    }
                }
            })
            cont.invokeOnCancellation { try { ws.cancel() } catch (ignored: Exception) { } }
        }
    }

    private fun configMessage(): String =
        "X-Timestamp:${jsDateString()}\r\n" +
            "Content-Type:application/json; charset=utf-8\r\n" +
            "Path:speech.config\r\n\r\n" +
            "{\"context\":{\"synthesis\":{\"audio\":{\"metadataoptions\":{" +
            "\"sentenceBoundaryEnabled\":\"false\",\"wordBoundaryEnabled\":\"true\"}," +
            "\"outputFormat\":\"audio-24khz-48kbitrate-mono-mp3\"}}}}\r\n"

    private fun ssmlMessage(requestId: String, voice: String, escapedText: String): String {
        val ssml = "<speak version='1.0' xmlns='http://www.w3.org/2001/10/synthesis' xml:lang='en-US'>" +
            "<voice name='$voice'>" +
            "<prosody pitch='+0Hz' rate='+0%' volume='+0%'>$escapedText</prosody>" +
            "</voice></speak>"
        // الـ Z الزيادة في الآخر مش غلطة — دي بَج في الخدمة والمكتبة بتعملها كده.
        return "X-RequestId:$requestId\r\n" +
            "Content-Type:application/ssml+xml\r\n" +
            "X-Timestamp:${jsDateString()}Z\r\n" +
            "Path:ssml\r\n\r\n" +
            ssml
    }

    /** تاريخ بصيغة JavaScript (UTC): "Tue Dec 01 2026 02:15:30 GMT+0000 (Coordinated Universal Time)". */
    private fun jsDateString(): String {
        val fmt = SimpleDateFormat(
            "EEE MMM dd yyyy HH:mm:ss 'GMT+0000 (Coordinated Universal Time)'",
            Locale.US
        )
        fmt.timeZone = TimeZone.getTimeZone("UTC")
        return fmt.format(Date())
    }

    private fun randomMuid(): String {
        val bytes = ByteArray(16)
        SecureRandom().nextBytes(bytes)
        val hex = "0123456789ABCDEF"
        val sb = StringBuilder(32)
        for (b in bytes) {
            sb.append(hex[(b.toInt() ushr 4) and 0xF])
            sb.append(hex[b.toInt() and 0xF])
        }
        return sb.toString()
    }

    private fun indexOfDoubleCrLf(bytes: ByteArray): Int {
        for (i in 0 until bytes.size - 3) {
            if (bytes[i] == '\r'.code.toByte() && bytes[i + 1] == '\n'.code.toByte() &&
                bytes[i + 2] == '\r'.code.toByte() && bytes[i + 3] == '\n'.code.toByte()
            ) return i
        }
        return -1
    }

    private fun parseHeaders(headerBytes: ByteArray): Map<String, String> {
        val out = mutableMapOf<String, String>()
        val text = String(headerBytes, Charsets.UTF_8)
        for (line in text.split("\r\n")) {
            val idx = line.indexOf(':')
            if (idx > 0) out[line.substring(0, idx).trim()] = line.substring(idx + 1).trim()
        }
        return out
    }

    /** الخدمة مبتقبلش شوية حروف تحكم (أهمها التاب العمودي اللي بييجي من ملفات OCR). */
    private fun removeIncompatibleCharacters(text: String): String {
        val sb = StringBuilder(text.length)
        for (c in text) {
            val code = c.code
            if ((code in 0..8) || (code in 11..12) || (code in 14..31)) sb.append(' ')
            else sb.append(c)
        }
        return sb.toString()
    }

    private fun escapeXml(text: String): String =
        text.replace("&", "&amp;").replace("<", "&lt;").replace(">", "&gt;")

    /** يقسّم النص لأجزاء كل واحد ≤ maxBytes بايت UTF-8، من غير ما يقص حرف
     *  في النص، ويفضّل القص عند مسافة أو سطر جديد. */
    fun splitByUtf8Bytes(text: String, maxBytes: Int): List<String> {
        if (text.toByteArray(Charsets.UTF_8).size <= maxBytes) return listOf(text)
        val pieces = mutableListOf<String>()
        var start = 0
        while (start < text.length) {
            var end = start
            var bytes = 0
            var lastBreak = -1
            while (end < text.length) {
                val c = text[end]
                val cb = when {
                    c.code < 0x80 -> 1
                    c.code < 0x800 -> 2
                    c.isHighSurrogate() -> 4
                    else -> 3
                }
                if (bytes + cb > maxBytes) break
                bytes += cb
                if (c == ' ' || c == '\n') lastBreak = end
                end++
                if (c.isHighSurrogate() && end < text.length && text[end].isLowSurrogate()) end++
            }
            if (end == start) end = start + 1
            // القص عند آخر مسافة/سطر جديد — ونخلّي الحرف الفاصل في آخر المقطع
            // الحالي (مش نرميه)، عشان لما المقاطع تتركب ورا بعض النص يرجع زي ما هو.
            var cut = end
            if (end < text.length && lastBreak > start) cut = lastBreak + 1
            pieces.add(text.substring(start, cut))
            start = cut
        }
        return pieces
    }

    /** يفك ترميز MP3 لـ PCM 16-bit أحادي 24kHz (نفس صيغة باقي المزودين). */
    private fun decodeMp3ToPcm24k(mp3: ByteArray): ByteArray {
        val tmp = File(cacheDir, "edge-tts-${System.currentTimeMillis()}.mp3")
        try {
            tmp.writeBytes(mp3)
            val extractor = MediaExtractor()
            try {
                extractor.setDataSource(tmp.absolutePath)
                var trackIndex = -1
                var format: MediaFormat? = null
                for (i in 0 until extractor.trackCount) {
                    val f = extractor.getTrackFormat(i)
                    if ((f.getString(MediaFormat.KEY_MIME) ?: "").startsWith("audio/")) {
                        trackIndex = i
                        format = f
                        break
                    }
                }
                if (trackIndex < 0 || format == null) {
                    throw ProviderFailureException("Edge TTS رجّع صوت مش قادر أفك ترميزه")
                }
                extractor.selectTrack(trackIndex)
                val mime = format.getString(MediaFormat.KEY_MIME) ?: "audio/mpeg"
                var sampleRate = try { format.getInteger(MediaFormat.KEY_SAMPLE_RATE) } catch (e: Exception) { 24000 }
                var channels = try { format.getInteger(MediaFormat.KEY_CHANNEL_COUNT) } catch (e: Exception) { 1 }
                val codec = MediaCodec.createDecoderByType(mime)
                try {
                    codec.configure(format, null, null, 0)
                    codec.start()
                    val pcmBytes = ByteArrayOutputStream()
                    val info = MediaCodec.BufferInfo()
                    var inputDone = false
                    var outputDone = false
                    var idleTries = 0
                    while (!outputDone) {
                        if (!inputDone) {
                            val inIndex = codec.dequeueInputBuffer(10_000)
                            if (inIndex >= 0) {
                                val buffer = codec.getInputBuffer(inIndex)
                                if (buffer == null) {
                                    codec.queueInputBuffer(inIndex, 0, 0, 0, 0)
                                } else {
                                    val sample = extractor.readSampleData(buffer, 0)
                                    if (sample < 0) {
                                        codec.queueInputBuffer(
                                            inIndex, 0, 0, 0,
                                            MediaCodec.BUFFER_FLAG_END_OF_STREAM
                                        )
                                        inputDone = true
                                    } else {
                                        codec.queueInputBuffer(inIndex, 0, sample, extractor.sampleTime, 0)
                                        extractor.advance()
                                    }
                                }
                            }
                        }
                        val outIndex = codec.dequeueOutputBuffer(info, 10_000)
                        when {
                            outIndex >= 0 -> {
                                idleTries = 0
                                val buffer = codec.getOutputBuffer(outIndex)
                                if (buffer != null && info.size > 0) {
                                    val chunk = ByteArray(info.size)
                                    buffer.position(info.offset)
                                    buffer.get(chunk)
                                    pcmBytes.write(chunk)
                                }
                                codec.releaseOutputBuffer(outIndex, false)
                                if (info.flags and MediaCodec.BUFFER_FLAG_END_OF_STREAM != 0) {
                                    outputDone = true
                                }
                            }
                            outIndex == MediaCodec.INFO_OUTPUT_FORMAT_CHANGED -> {
                                val outFormat = codec.outputFormat
                                try { sampleRate = outFormat.getInteger(MediaFormat.KEY_SAMPLE_RATE) } catch (ignored: Exception) { }
                                try { channels = outFormat.getInteger(MediaFormat.KEY_CHANNEL_COUNT) } catch (ignored: Exception) { }
                            }
                            else -> {
                                // INFO_TRY_AGAIN_LATER — لو الدخل خلص ومفيش خرج، متلفّش للأبد.
                                if (inputDone && ++idleTries > 200) {
                                    throw ProviderFailureException("Edge TTS رجّع صوت مش قادر أفك ترميزه")
                                }
                            }
                        }
                    }
                    codec.stop()
                    val raw = pcmBytes.toByteArray()
                    if (raw.isEmpty()) throw ProviderFailureException("Edge TTS رجّع صوت فاضي")
                    // PCM 16-bit متداخل → أحادي بالمتوسط، وبعدين إعادة عيّنة لـ 24kHz.
                    val frames = raw.size / 2 / channels.coerceAtLeast(1)
                    val mono = ShortArray(frames)
                    for (i in 0 until frames) {
                        var sum = 0
                        for (c in 0 until channels) {
                            val off = (i * channels + c) * 2
                            val s = (raw[off].toInt() and 0xFF) or (raw[off + 1].toInt() shl 8)
                            sum += s
                        }
                        mono[i] = (sum / channels).toShort()
                    }
                    return AudioUtils.resamplePcm16MonoTo24k(mono, sampleRate)
                } finally {
                    try { codec.release() } catch (ignored: Exception) { }
                }
            } finally {
                try { extractor.release() } catch (ignored: Exception) { }
            }
        } finally {
            try { tmp.delete() } catch (ignored: Exception) { }
        }
    }
}
