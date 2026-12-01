package com.memo.voicestudio.data

// (Build 59 rerun: إعادة تشغيل بعد فشل التشغيل 59 — خدمة الكاش في GitHub كانت واقعة وقتها.)

import com.google.gson.Gson
import com.google.gson.JsonArray
import com.google.gson.JsonNull
import com.google.gson.JsonObject
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.TimeoutCancellationException
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withTimeout
import okhttp3.Call
import okhttp3.Callback
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import okhttp3.Response
import java.io.ByteArrayOutputStream
import java.io.IOException
import java.security.SecureRandom
import java.util.concurrent.TimeUnit
import kotlin.coroutines.resume
import kotlin.coroutines.resumeWithException

/** صوت VoiceTuT واحد من الـ 19 صوت المدمجة في الصفحة — الاسم الإنجليزي هو اللي بيتبعت للـ API، والاسم العربي للعرض. (Build 59) */
data class VoiceTutSpeaker(val name: String, val arabicName: String, val gender: String)

/**
 * VoiceTuT-TTS (Build 58 — تجريبي): صوت مصري من صفحة تجربة مجانية على HuggingFace
 * (موديل مفتوح المصدر متدرّب على بودكاست مصري — 19 صوت: محمد للرجالة، ياسمين للستات).
 * من غير مفتاح ومن غير حساب — التطبيق بينده API صفحة التجربة (Gradio queue).
 *
 * الصفحة بتشتغل على ZeroGPU (كارت شاشة مشترك مجاني): بتولّد بسرعة وهي صاحية
 * (جملة قصيرة خدت ~7 ثواني في اختبار حي)، بس بتنام لما محدش يستخدمها فأول طلب
 * ممكن ياخد دقايق أو يفشل، وفيه حد 3000 حرف للطلب الواحد وحصة GPU مجانية.
 * عشان كده المزوّد ده يدوي بس (مش في السلسلة التلقائية)، وأي فشل هنا بيترمي
 * ProviderFailureException عشان السلسلة تكمّل مع البديل — زي باقي المزودين.
 *
 * بروتوكول Gradio queue (v5، اتأكد حيًا من نفس الصفحة):
 * 1) POST {base}/gradio_api/queue/join بجسم {"data": [...], "fn_index": 2,
 *    "session_hash": "<32-hex>"} — بيرجع {"event_id": "..."}.
 *    fn_index = 2 هو ترتيب /synthesize في /config (info=0، normalize=1،
 *    synthesize=2، stream=3).
 * 2) GET {base}/gradio_api/queue/data?session_hash=<نفس الهاش> كـ SSE —
 *    سطور "data: {msg: ...}": estimation وprocess_starts بيتجاهلوا،
 *    وprocess_completed بيجيب رابط الـ WAV، وprocess_failed/error فشل.
 * 3) تنزيل الـ WAV من الرابط (مطلق أو نسبي) وتحويله لـ PCM 24kHz مونو.
 * الصوت الناتج WAV 24kHz مونو 16-bit — نفس صيغة باقي المزودين.
 */
class VoiceTutTts(
    /** عميل HTTP — بيتعمل لوحده بمهلة 180 ثانية؛ البراميتر موجود عشان الاختبار المعزول. */
    private val http: OkHttpClient = defaultClient(),
    /** مهلة المقطع الواحد — الافتراضي 180 ثانية؛ الاختبار بيمرّر قيمة قصيرة. */
    private val pieceTimeoutMs: Long = PIECE_TIMEOUT_MS
) {

    /** نتيجة سطر SSE واحد: صوت جاهز، أو فشل، أو سطر بيتجاهل (estimation/start). */
    sealed class SseEvent {
        data class Completed(val wavUrl: String) : SseEvent()
        data class Failed(val message: String) : SseEvent()
        object Ignored : SseEvent()
    }

    companion object {
        /** عميل خاص بـ VoiceTuT — مهلة القراءة 180 ثانية عشان صحيان ZeroGPU البارد. */
        private fun defaultClient(): OkHttpClient = OkHttpClient.Builder()
            .connectTimeout(30, TimeUnit.SECONDS)
            .readTimeout(180, TimeUnit.SECONDS)
            .writeTimeout(30, TimeUnit.SECONDS)
            .build()
        const val SPACE_BASE = "https://mohammedaly22-voicetut-tts.hf.space"
        /** fn_index لـ /synthesize من /config — اتأكد حيًا (dependencies[2]). */
        const val SYNTHESIZE_FN_INDEX = 2
        /** أقصى حروف في طلب واحد عند الصفحة — المقطع اللي يعدّيها بيتقسّم. */
        const val MAX_CHARS_PER_CALL = 3000
        /** مهلة كل مقطع (اتصال + توليد + تنزيل) — صحيان ZeroGPU البارد ممكن ياخد دقايق. */
        const val PIECE_TIMEOUT_MS = 180_000L
        const val MALE_SPEAKER = "Mohammed"
        const val FEMALE_SPEAKER = "Yasmin"

        private val gson = Gson()

        /** صوت VoiceTuT حسب النوع — محمد للرجالة، ياسمين للستات. */
        fun speakerForGender(gender: String): String =
            if (gender == "male") MALE_SPEAKER else FEMALE_SPEAKER

        /** الـ 19 صوت المدمجة في صفحة VoiceTuT — من /info بتاع الصفحة. (Build 59) */
        val SPEAKERS = listOf(
            VoiceTutSpeaker("Ahmed", "أحمد", "male"),
            VoiceTutSpeaker("Ali", "علي", "male"),
            VoiceTutSpeaker("Hassan", "حسن", "male"),
            VoiceTutSpeaker("Karim", "كريم", "male"),
            VoiceTutSpeaker("Mahmoud", "محمود", "male"),
            VoiceTutSpeaker("Mohammed", "محمد", "male"),
            VoiceTutSpeaker("Mostafa", "مصطفى", "male"),
            VoiceTutSpeaker("Ramy", "رامي", "male"),
            VoiceTutSpeaker("Shaker", "شاكر", "male"),
            VoiceTutSpeaker("Tareq", "طارق", "male"),
            VoiceTutSpeaker("Yehia", "يحيى", "male"),
            VoiceTutSpeaker("Youssef", "يوسف", "male"),
            VoiceTutSpeaker("Hadeer", "هدير", "female"),
            VoiceTutSpeaker("Hanan", "حنان", "female"),
            VoiceTutSpeaker("Mariam", "مريم", "female"),
            VoiceTutSpeaker("Rana", "رنا", "female"),
            VoiceTutSpeaker("Sarah", "سارة", "female"),
            VoiceTutSpeaker("Yasmin", "ياسمين", "female"),
            VoiceTutSpeaker("Yara", "يارا", "female")
        )
        val MALE_SPEAKERS: List<VoiceTutSpeaker> = SPEAKERS.filter { it.gender == "male" }
        val FEMALE_SPEAKERS: List<VoiceTutSpeaker> = SPEAKERS.filter { it.gender == "female" }

        /** نوع صوت VoiceTuT بالاسم — null لو الاسم مش في القايمة. */
        fun genderOfSpeaker(name: String): String? = SPEAKERS.find { it.name == name }?.gender

        /** الاسم العربي لصوت VoiceTuT — الاسم نفسه لو مش في القايمة. */
        fun arabicNameOfSpeaker(name: String): String =
            SPEAKERS.find { it.name == name }?.arabicName ?: name

        /** الصوت الفعّال: المحفوظ لو في القايمة، وإلا افتراضي النوع (محمد/ياسمين). */
        fun resolveSpeaker(stored: String, gender: String): String =
            if (SPEAKERS.any { it.name == stored }) stored else speakerForGender(gender)

        /** بعد تغيير النوع: الصوت المحفوظ يفضل لو من النوع الجديد، وإلا يرجع للافتراضي (""). */
        fun speakerAfterGenderChange(stored: String, newGender: String): String =
            if (genderOfSpeaker(stored) == newGender) stored else ""

        /** مقدّم البودكاست: الصوت المختار لو في القايمة، وإلا ياسمين. */
        fun podcastHostSpeaker(stored: String): String =
            if (SPEAKERS.any { it.name == stored }) stored else FEMALE_SPEAKER

        /** ضيف البودكاست: افتراضي النوع المعاكس للمقدّم (مقدّم راجل ← ضيف ياسمين، مقدّم ست ← ضيف محمد). */
        fun podcastGuestSpeaker(hostSpeaker: String): String =
            if (genderOfSpeaker(hostSpeaker) == "male") FEMALE_SPEAKER else MALE_SPEAKER

        /** جسم طلب queue/join — الترتيب والقيم مطابقة لـ API الصفحة حرفيًا. */
        fun buildJoinBody(text: String, speaker: String, sessionHash: String): String {
            val data = JsonArray().apply {
                add(text)
                add("arz")
                add("preset")
                add(speaker)
                add(JsonNull.INSTANCE)
                add("")
                add(32)
                add(2.5)
                add(1.0)
                add(true)
            }
            val body = JsonObject().apply {
                add("data", data)
                addProperty("fn_index", SYNTHESIZE_FN_INDEX)
                addProperty("session_hash", sessionHash)
            }
            return gson.toJson(body)
        }

        private fun JsonObject.str(name: String): String? =
            get(name)?.takeIf { it.isJsonPrimitive }?.asString

        fun parseSseDataLine(line: String): SseEvent {
            if (!line.startsWith("data: ")) return SseEvent.Ignored
            val payload = line.removePrefix("data: ").trim()
            if (payload.isEmpty()) return SseEvent.Ignored
            val obj = try {
                gson.fromJson(payload, JsonObject::class.java)
            } catch (e: Exception) {
                return SseEvent.Ignored
            } ?: return SseEvent.Ignored
            return try {
                when (obj.str("msg")) {
                    "process_completed" -> {
                        val url = obj.getAsJsonObject("output")
                            ?.getAsJsonArray("data")
                            ?.get(0)?.asJsonObject?.str("url")
                        if (url.isNullOrBlank()) SseEvent.Failed("VoiceTuT رجّع من غير صوت")
                        else SseEvent.Completed(absoluteWavUrl(url))
                    }
                    "process_failed", "error" -> {
                        val err = obj.str("error")?.takeIf { it.isNotBlank() }
                            ?: obj.str("message")?.takeIf { it.isNotBlank() }
                        SseEvent.Failed(
                            if (err != null) "VoiceTuT فشل: $err"
                            else "VoiceTuT فشل في توليد الصوت"
                        )
                    }
                    else -> SseEvent.Ignored
                }
            } catch (e: Exception) {
                SseEvent.Ignored
            }
        }

        /** رابط الـ WAV ممكن ييجي مطلق أو نسبي — النسبي بيتركّب على الصفحة. */
        fun absoluteWavUrl(url: String): String =
            if (url.startsWith("http")) url else SPACE_BASE + url

        /** يقسّم النص لأجزاء كل واحد ≤ maxChars حرف، ويفضّل القص عند مسافة أو سطر جديد. */
        fun splitMaxChars(text: String, maxChars: Int = MAX_CHARS_PER_CALL): List<String> {
            if (text.length <= maxChars) return listOf(text)
            val pieces = mutableListOf<String>()
            var start = 0
            while (start < text.length) {
                var end = minOf(start + maxChars, text.length)
                if (end < text.length) {
                    var cut = -1
                    var i = end - 1
                    while (i > start) {
                        if (text[i] == ' ' || text[i] == '\n') {
                            cut = i + 1
                            break
                        }
                        i--
                    }
                    if (cut > start) end = cut
                }
                pieces.add(text.substring(start, end))
                start = end
            }
            return pieces
        }

        /** يحوّل أي خطأ أثناء توليد مقطع للاستثناء المناسب: المهلة والفشل العادي
         *  بيروحوا للبديل، والإلغاء من المستخدم بيعدّي زي ما هو. */
        fun toProviderFailure(e: Exception): Exception = when (e) {
            is TimeoutCancellationException -> ProviderFailureException("VoiceTuT مردّش — بنكمّل مع البديل…")
            is CancellationException -> e
            is ProviderFailureException -> e
            else -> ProviderFailureException("VoiceTuT مش شغال: ${e.message ?: ""}")
        }

        private fun le16(bytes: ByteArray, off: Int): Int =
            (bytes[off].toInt() and 0xFF) or ((bytes[off + 1].toInt() and 0xFF) shl 8)

        private fun le32(bytes: ByteArray, off: Int): Int =
            (bytes[off].toInt() and 0xFF) or
                ((bytes[off + 1].toInt() and 0xFF) shl 8) or
                ((bytes[off + 2].toInt() and 0xFF) shl 16) or
                ((bytes[off + 3].toInt() and 0xFF) shl 24)

        /**
         * يحوّل WAV لـ PCM 16-bit أحادي 24kHz (نفس صيغة باقي المزودين):
         * 24kHz مونو بيعدّي زي ما هو، والستيريو بيتوسط لقناة واحدة،
         * وأي معدل عيّنة تاني بيتعاد عيّنته بـ AudioUtils (كود موجود ومتجرّب).
         */
        fun wavToPcm24kMono(wav: ByteArray): ByteArray {
            if (wav.size < 44) throw ProviderFailureException("VoiceTuT رجّع صوت مش قادر أفك ترميزه")
            if (!(wav[0] == 'R'.code.toByte() && wav[1] == 'I'.code.toByte() &&
                        wav[2] == 'F'.code.toByte() && wav[3] == 'F'.code.toByte() &&
                        wav[8] == 'W'.code.toByte() && wav[9] == 'A'.code.toByte() &&
                        wav[10] == 'V'.code.toByte() && wav[11] == 'E'.code.toByte())
            ) throw ProviderFailureException("VoiceTuT رجّع صوت مش قادر أفك ترميزه")
            var audioFormat = -1
            var channels = -1
            var sampleRate = -1
            var bits = -1
            var dataStart = -1
            var dataSize = 0
            var pos = 12
            while (pos + 8 <= wav.size) {
                val id = String(wav, pos, 4, Charsets.US_ASCII)
                val size = le32(wav, pos + 4)
                val chunkStart = pos + 8
                if (chunkStart > wav.size) break
                when (id) {
                    "fmt " -> {
                        if (chunkStart + 16 <= wav.size) {
                            audioFormat = le16(wav, chunkStart)
                            channels = le16(wav, chunkStart + 2)
                            sampleRate = le32(wav, chunkStart + 4)
                            bits = le16(wav, chunkStart + 14)
                        }
                    }
                    "data" -> {
                        dataStart = chunkStart
                        dataSize = size
                        break
                    }
                }
                // بايت حشو بعد المقاطع الفردية الطول.
                pos = chunkStart + size + (size % 2)
            }
            if (audioFormat != 1 || bits != 16 || channels < 1 || sampleRate <= 0 ||
                dataStart < 0 || dataStart >= wav.size
            ) throw ProviderFailureException("VoiceTuT رجّع صوت مش قادر أفك ترميزه")
            val actualDataSize = minOf(dataSize, wav.size - dataStart).coerceAtLeast(0)
            if (actualDataSize == 0) throw ProviderFailureException("VoiceTuT رجّع صوت فاضي")
            val raw = wav.copyOfRange(dataStart, dataStart + actualDataSize)
            // الحالة الشائعة (24kHz مونو — زي ما الصفحة بترجّع فعلاً): تمرير مباشر.
            if (channels == 1 && sampleRate == 24000) return raw
            val frames = actualDataSize / 2 / channels
            if (frames == 0) throw ProviderFailureException("VoiceTuT رجّع صوت فاضي")
            val mono = ShortArray(frames)
            for (i in 0 until frames) {
                var sum = 0
                for (c in 0 until channels) {
                    val off = (i * channels + c) * 2
                    if (off + 1 >= raw.size) break
                    val s = (raw[off].toInt() and 0xFF) or (raw[off + 1].toInt() shl 8)
                    sum += s
                }
                mono[i] = (sum / channels).toShort()
            }
            return AudioUtils.resamplePcm16MonoTo24k(mono, sampleRate)
        }
    }

    /** يولّد صوت لمقطع كامل — بيرجع PCM 16-bit أحادي 24kHz (نفس صيغة باقي المزودين).
     *  أي فشل بيترمي ProviderFailureException عشان السلسلة تكمّل مع البديل.
     *  (Build 59: الصوت المختار صراحةً بيكسب، وإلا افتراضي النوع.) */
    suspend fun speakChunk(chunk: String, gender: String, speaker: String = ""): ByteArray {
        val resolved = resolveSpeaker(speaker, gender)
        val pieces = splitMaxChars(chunk)
        val pcmAcc = ByteArrayOutputStream()
        for (piece in pieces) {
            val pcm = try {
                withTimeout(pieceTimeoutMs) { synthesizePiece(piece, resolved) }
            } catch (e: Exception) {
                throw toProviderFailure(e)
            }
            pcmAcc.write(pcm)
        }
        if (pcmAcc.size() == 0) throw ProviderFailureException("VoiceTuT رجّع صوت فاضي")
        return pcmAcc.toByteArray()
    }

    /** طلب Gradio واحد على الصفحة: join ثم انتظار الـ SSE ثم تنزيل الـ WAV. */
    private suspend fun synthesizePiece(text: String, speaker: String): ByteArray {
        val sessionHash = randomHex32()
        // 1) join — بيحجز مكان في الطابور ويرجع event_id.
        val joinBody = buildJoinBody(text, speaker, sessionHash)
            .toRequestBody("application/json".toMediaType())
        val joinRequest = Request.Builder()
            .url("$SPACE_BASE/gradio_api/queue/join")
            .post(joinBody)
            .build()
        http.newCall(joinRequest).executeCancellable().use { resp ->
            if (!resp.isSuccessful) throw ProviderFailureException("VoiceTuT مش شغال (${resp.code})")
            val bodyStr = resp.body?.string() ?: ""
            val eventId = try {
                gson.fromJson(bodyStr, JsonObject::class.java)
                    ?.get("event_id")?.takeIf { it.isJsonPrimitive }?.asString
            } catch (e: Exception) {
                null
            }
            if (eventId.isNullOrBlank()) throw ProviderFailureException("VoiceTuT ردّ رد مش مفهوم")
        }
        // 2) SSE — استنى process_completed اللي بيجيب رابط الـ WAV.
        val wavUrl = waitForWavUrl(sessionHash)
        // 3) تنزيل الـ WAV وتحويله لـ PCM.
        val wavBytes = http.newCall(Request.Builder().url(wavUrl).build())
            .executeCancellable().use { resp ->
                if (!resp.isSuccessful) throw ProviderFailureException("VoiceTuT مش شغال (${resp.code})")
                resp.body?.bytes() ?: ByteArray(0)
            }
        if (wavBytes.isEmpty()) throw ProviderFailureException("VoiceTuT رجّع صوت فاضي")
        return wavToPcm24kMono(wavBytes)
    }

    /** يقرأ سطور الـ SSE لحد ما ييجي process_completed (أو فشل/قطع اتصال). */
    private suspend fun waitForWavUrl(sessionHash: String): String =
        suspendCancellableCoroutine { cont ->
            val request = Request.Builder()
                .url("$SPACE_BASE/gradio_api/queue/data?session_hash=$sessionHash")
                .header("Accept", "text/event-stream")
                .build()
            val call = http.newCall(request)
            cont.invokeOnCancellation { try { call.cancel() } catch (ignored: Exception) { } }
            call.enqueue(object : Callback {
                override fun onFailure(call: Call, e: IOException) {
                    if (cont.isActive) cont.resumeWithException(
                        if (e is CancellationException) e
                        else ProviderFailureException("VoiceTuT مش شغال: ${e.message ?: "خطأ في الاتصال"}")
                    )
                }

                override fun onResponse(call: Call, response: Response) {
                    response.use {
                        if (!it.isSuccessful) {
                            if (cont.isActive) cont.resumeWithException(
                                ProviderFailureException("VoiceTuT مش شغال (${it.code})")
                            )
                            return
                        }
                        try {
                            val source = it.body?.source()
                            if (source == null) {
                                if (cont.isActive) cont.resumeWithException(
                                    ProviderFailureException("VoiceTuT ردّ رد مش مفهوم")
                                )
                                return
                            }
                            while (true) {
                                val line = try {
                                    source.readUtf8Line()
                                } catch (e: IOException) {
                                    if (cont.isActive) cont.resumeWithException(
                                        ProviderFailureException("VoiceTuT قفل الاتصال قبل ما يكمّل الصوت")
                                    )
                                    return
                                } ?: break
                                when (val ev = parseSseDataLine(line)) {
                                    is SseEvent.Completed -> {
                                        if (cont.isActive) cont.resume(ev.wavUrl)
                                        return
                                    }
                                    is SseEvent.Failed -> {
                                        if (cont.isActive) cont.resumeWithException(
                                            ProviderFailureException(ev.message)
                                        )
                                        return
                                    }
                                    is SseEvent.Ignored -> {
                                        // estimation / process_starts — كمّل القراءة.
                                    }
                                }
                            }
                            if (cont.isActive) cont.resumeWithException(
                                ProviderFailureException("VoiceTuT قفل الاتصال قبل ما يكمّل الصوت")
                            )
                        } catch (e: Exception) {
                            if (cont.isActive) cont.resumeWithException(
                                if (e is CancellationException) e
                                else ProviderFailureException("VoiceTuT ردّ رد مش مفهوم")
                            )
                        }
                    }
                }
            })
        }

    /** تنفيذ طلب OkHttp قابل للإلغاء فعلاً — نفس نمط GeminiRepository. */
    private suspend fun Call.executeCancellable(): Response =
        suspendCancellableCoroutine { cont ->
            cont.invokeOnCancellation { try { cancel() } catch (ignored: Exception) { } }
            enqueue(object : Callback {
                override fun onFailure(call: Call, e: IOException) {
                    if (!cont.isActive) return
                    cont.resumeWithException(e)
                }

                override fun onResponse(call: Call, response: Response) {
                    if (cont.isActive) cont.resume(response)
                    else try {
                        response.close()
                    } catch (ignored: Exception) {
                    }
                }
            })
        }

    private fun randomHex32(): String {
        val bytes = ByteArray(16)
        SecureRandom().nextBytes(bytes)
        val hex = "0123456789abcdef"
        val sb = StringBuilder(32)
        for (b in bytes) {
            sb.append(hex[(b.toInt() ushr 4) and 0xF])
            sb.append(hex[b.toInt() and 0xF])
        }
        return sb.toString()
    }
}
