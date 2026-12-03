package com.memo.voicestudio.data

import android.content.Context
import android.net.ConnectivityManager
import android.net.NetworkCapabilities
import android.graphics.Bitmap
import android.speech.tts.TextToSpeech
import android.speech.tts.UtteranceProgressListener
import android.util.Base64
import com.google.gson.Gson
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.TimeoutCancellationException
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeout
import kotlinx.coroutines.withTimeoutOrNull
import kotlinx.coroutines.Dispatchers
import okhttp3.Call
import okhttp3.Callback
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.MultipartBody
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.asRequestBody
import okhttp3.RequestBody.Companion.toRequestBody
import org.json.JSONObject
import retrofit2.Response
import retrofit2.Retrofit
import retrofit2.converter.gson.GsonConverterFactory
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.IOException
import java.security.MessageDigest
import java.util.Locale
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.atomic.AtomicReference
import kotlin.coroutines.resume
import kotlin.coroutines.resumeWithException

open class RateLimitException : Exception()

/** الخدمة مشغولة مؤقتًا (ضغط عالي) — تُعامل مثل تجاوز الحد: إعادة محاولة أو التبديل للبديل. */
class ServiceOverloadedException : RateLimitException()

/** رصيد المزوّد المجاني خلص — يُعامل مثل تجاوز الحد: التبديل للبديل. */
class CreditExhaustedException(message: String) : Exception(message)

/** المزوّد رفض الطلب أو حصله خطأ داخلي (400 أو 500 مثلاً) — يستاهل التبديل للمزوّد البديل زي الضغط تمامًا. (Build 68: open عشان OfflineTranscriptionFailure يورثه ويشيل التشخيص معاه.) */
open class ProviderFailureException(message: String) : Exception(message)

/** 429 من Gemini مع نوع الليمت معروف (من الـ quotaId في جسم الخطأ):
 *  perDay = ليمت النهارده خلص (مفيش فايدة من الانتظار)،
 *  perDay = false يعني ليمت الدقيقة (الانتظار 65 ثانية غالبًا بيكفي). (Build 53) */
class GeminiQuotaException(val perDay: Boolean) : RateLimitException()

/** (Build 56) مفاتيح المزوّد بالترتيب — الأول افتراضي، والتاني احتياطي
 *  (من حساب تاني). الفاضي والمكرر بيتشالوا، فلو مفيش مفتاح تاني بترجع الأول بس. */
fun keysFor(key1: String, key2: String): List<String> =
    listOf(key1.trim(), key2.trim()).filter { it.isNotEmpty() }.distinct()

    /** يرمي الاستثناء المناسب لرد غير ناجح: رفض المزوّد للطلب (400) أو أخطاء السيرفر (5xx) تتبدّل للبديل، والباقي خطأ عادي بنفس رسالته. */
    private fun throwServiceError(prefix: String, code: Int, detail: String): Nothing {
        val msg = "$prefix ($code)$detail"
        // (Build 53: 404 كمان فشل يستاهل التبديل — موديل Gemini اللي اتقفل
        // (2.5 و3.1 بعد 18 ديسمبر 2026) بيرجع 404، والسلسلة لازم تتخطاه للموديل اللي بعده.)
        if (code == 400 || code == 404 || code in 500..599) throw ProviderFailureException(msg)
        throw IllegalStateException(msg)
    }

/**
 * كل التعامل مع Gemini API هنا:
 * - التفريغ: gemini-3.5-transcribe (باقة مجانية: حتى ساعة في الطلب، ~25 طلب/يوم)
 * - الصوت: gemini-2.5-flash-preview-tts (باقة مجانية، عربي مصري وفصحى)
 * - قراءة الصور وPDF المصوّر: gemini-3.8-flash
 * - بدائل احتياطية عند انتهاء الحد أو الضغط أو الرصيد: التفريغ Groq ثم Deepgram،
 *   والصوت Azure ثم ElevenLabs ثم Cartesia (كل واحد بمفتاح مجاني من الإعدادات).
 * - المستخدم يقدر يختار مزوّد معيّن من الإعدادات — يتجرب الأول، ولو فشل
 *   السلسلة تكمّل مع باقي المزودين بنفس الترتيب الافتراضي.
 *
 * الأصوات (أسماء رسمية موثّقة من Google، 30 صوتًا جاهزًا):
 * Google لا تصنّف الأصوات رسميًا لرجل/امرأة، فالتقسيم هنا حسب الوصف
 * الموثّق لكل صوت: نسائي Kore/Aoede/Leda/Zephyr/Sulafat،
 * رجالي Charon/Fenrir/Puck/Orus/Gacrux. والمستخدم يقدر يختار أي صوت
 * من القائمة الكاملة من واجهة التطبيق.
 */
class GeminiRepository(private val context: Context) {

    private val gson = Gson()

    private val http = OkHttpClient.Builder()
        .connectTimeout(60, TimeUnit.SECONDS)
        .readTimeout(120, TimeUnit.SECONDS)
        .writeTimeout(600, TimeUnit.SECONDS)
        .build()

    // (Build 49: عميل منفصل لاستماع Gemini لفيديو يوتيوب — الفيديو الطويل ممكن ياخد دقايق في المعالجة،
    // فمهلة القراءة هنا 300 ثانية مش 120 زي باقي الطلبات.)
    private val listenHttp = OkHttpClient.Builder()
        .connectTimeout(30, TimeUnit.SECONDS)
        .readTimeout(300, TimeUnit.SECONDS)
        .writeTimeout(30, TimeUnit.SECONDS)
        .build()

    private val api: GeminiApi = Retrofit.Builder()
        .baseUrl("https://generativelanguage.googleapis.com/")
        .client(http)
        .addConverterFactory(GsonConverterFactory.create(gson))
        .build()
        .create(GeminiApi::class.java)

    // (Build 53: Edge TTS — مزوّد صوت تجريبي من غير مفتاح.)
    private val edgeTts = EdgeTts(http, context.cacheDir)

    // (Build 58: VoiceTuT — صوت مصري من صفحة تجربة HuggingFace، من غير مفتاح.
    // يدوي بس، مش في السلسلة التلقائية.)
    private val voiceTutTts = VoiceTutTts()

    // (Build 60: حزمة "من غير نت" — sherpa-onnx: تفريغ Whisper وصوت Piper
    // على الموبايل من غير إنترنت. التفريغ بديل تلقائي أخير لو الحزمة متحمّلة،
    // والصوت يدوي بس (مش في السلسلة التلقائية) زي VoiceTuT.)
    val offlinePack = OfflinePack(context, http)

    // (Build 54: عدّادات استهلاك المزودين — بتتعدّ بس لما الطلب ينجح فعلاً.)
    val usage = UsageStore(context)

    /** فيه إنترنت فعلاً ولا لأ — ConnectivityManager + NetworkCapabilities.
     *  (Build 65: مفيش نت = الحزمة من غير نت تتقدّم على السحابة، من غير ما
     *  نستنى مهلة Gemini الـ 90 ثانية على الفاضي. لو الفحص نفسه فشل لأي سبب،
     *  بنفترض فيه نت — السلوك القديم — عشان منكسرش حاجة شغالة.) */
    fun isOnline(): Boolean {
        return try {
            val cm = context.getSystemService(Context.CONNECTIVITY_SERVICE) as? ConnectivityManager
                ?: return true
            val network = cm.activeNetwork ?: return false
            val caps = cm.getNetworkCapabilities(network) ?: return false
            caps.hasCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET) &&
                caps.hasCapability(NetworkCapabilities.NET_CAPABILITY_VALIDATED)
        } catch (e: Exception) {
            true
        }
    }

    /**
     * تنفيذ طلب OkHttp قابل للإلغاء فعلاً — لما المستخدم يدوس "إيقاف" أثناء
     * التفريغ أو توليد الصوت، الطلب الشغال يتقطع فورًا بدل ما يستنى لحد ما
     * يخلص (الـ execute() العادي بيستنى ومبيستجيبش للإلغاء، فزرار الإيقاف
     * كان باين إنه مش شغال).
     */
    private suspend fun Call.executeCancellable(): okhttp3.Response =
        suspendCancellableCoroutine { cont ->
            cont.invokeOnCancellation { try { cancel() } catch (ignored: Exception) { } }
            enqueue(object : Callback {
                override fun onFailure(call: Call, e: IOException) {
                    if (cont.isCancelled) return
                    cont.resumeWithException(e)
                }

                override fun onResponse(call: Call, response: okhttp3.Response) {
                    cont.resume(response)
                }
            })
        }

    companion object {
        const val TRANSCRIBE_MODEL = "gemini-3.5-transcribe"
        const val TTS_MODEL = "gemini-2.5-flash-preview-tts"
        // (Build 53: موديلات Gemini للنطق — كل موديل ليه ليمت يومي مستقل
        // (3 طلبات/دقيقة، 10 آلاف توكن/دقيقة، 10 طلبات/يوم)، فالـ 4 مع بعض
        // بيدّوا 40 طلب في اليوم بدل 10. اتأكد من حساب ميمو نفسه إن التلاتة
        // الجداد متاحين لمفتاحه وليمت كل واحد 10/يوم. ملحوظة: 2.5 و3.1
        // بيتقفلوا 18 ديسمبر 2026 — بعدها بيرجعوا 404 والسلسلة بتتخطاهم.)
        const val TTS_MODEL_38 = "gemini-3.8-flash-tts"
        const val TTS_MODEL_38_LITE = "gemini-3.8-flash-lite-tts"
        const val TTS_MODEL_31 = "gemini-3.1-flash-tts-preview"
        val GEMINI_TTS_MODELS = listOf(TTS_MODEL, TTS_MODEL_38, TTS_MODEL_38_LITE, TTS_MODEL_31)
        /** تاريخ البناء الحالي (YYYY-MM-DD) — يتحدّث مع كل نسخة جديدة، لأن رقم
         *  النسخة ثابت (versionCode 1) ومينفعش نعتمد عليه في كشف التحديثات. */
        const val BUILD_DATE = "2026-12-03"
        const val VISION_MODEL = "gemini-3.8-flash"
        const val TEXT_MODEL = "gemini-3.8-flash"
        const val PODCAST_HOST_VOICE = "Zephyr"
        const val PODCAST_GUEST_VOICE = "Charon"
        const val GROQ_STT_URL = "https://api.groq.com/openai/v1/audio/transcriptions"
        const val GROQ_STT_MODEL = "whisper-large-v3-turbo"
        const val GROQ_MAX_FILE_BYTES = 25L * 1024L * 1024L
        const val AZURE_EG_FEMALE_VOICE = "ar-EG-SalmaNeural"
        const val AZURE_EG_MALE_VOICE = "ar-EG-ShakirNeural"
        const val DEEPGRAM_STT_URL = "https://api.deepgram.com/v1/listen?model=nova-3&language=ar-EG&smart_format=true"
        const val OCR_SPACE_URL = "https://api.ocr.space/parse/image"
        const val ELEVENLABS_TTS_URL = "https://api.elevenlabs.io/v1/text-to-speech"
        const val ELEVENLABS_TTS_MODEL = "eleven_turbo_v2_5"
        const val ELEVENLABS_MALE_VOICE = "pNInz6obpgDQGcFmaJgB"
        const val ELEVENLABS_FEMALE_VOICE = "21m00Tcm4TlvDq8ikWAM"
        const val CARTESIA_TTS_URL = "https://api.cartesia.ai/tts/bytes"
        const val CARTESIA_TTS_MODEL = "sonic-3.6"
        // (Build 48: صوت Cartesia كان صوت واحد ثابت — Skylar (ست) — مهما كان النوع المختار،
        // فأي توليد من Cartesia كان بيطلع بصوت ست حتى لو مختار "راجل". بقى صوتين: Daniel للراجل وSkylar للست.)
        const val CARTESIA_FEMALE_VOICE = "db6b0ed5-d5d3-463d-ae85-518a07d3c2b4" // Skylar — ست
        const val CARTESIA_MALE_VOICE = "47c38ca4-5f35-497b-b1a3-415245fb35e1" // Daniel — راجل
        const val GROQ_MODELS_URL = "https://api.groq.com/openai/v1/models"
        // (Build 56: شات Groq لكتابة حوار البودكاست — نفس مفتاح التفريغ، من غير تسجيل جديد.
        // لاما 3.3 70B: 30 طلب/دقيقة، 1000 طلب/يوم، من غير كارت.)
        const val GROQ_CHAT_URL = "https://api.groq.com/openai/v1/chat/completions"
        const val GROQ_CHAT_MODEL = "llama-3.3-70b-versatile"
        // (Build 56: شات OpenRouter لكتابة حوار البودكاست — بديل تالت بعد Groq.
        // الموديلات اللي آخرها ‎:free ببلاش: 20 طلب/دقيقة، 50 طلب/يوم
        // (1000/يوم بعد شراء 10 دولار رصيد مرة واحدة — مش مطلوب).
        // قائمة الموديلات المجانية بتتغير، فـ 404/410 على الموديل بتتعامل كفشل مش كانهيار.)
        const val OPENROUTER_CHAT_URL = "https://openrouter.ai/api/v1/chat/completions"
        const val OPENROUTER_CHAT_MODEL = "meta-llama/llama-3.3-70b-instruct:free"
        const val OPENROUTER_KEY_URL = "https://openrouter.ai/api/v1/key"
        const val DEEPGRAM_PROJECTS_URL = "https://api.deepgram.com/v1/projects"
        const val ELEVENLABS_USER_URL = "https://api.elevenlabs.io/v1/user"
        const val CARTESIA_VOICES_URL = "https://api.cartesia.ai/voices"
        const val CARTESIA_API_VERSION = "2024-06-10"

        /** أقصى طول للجزء الواحد عند التفريغ (50 دقيقة — أقل من حد الساعة) */
        const val MAX_SEGMENT_MS = 50L * 60L * 1000L

        /** أقصى طول لنص طلب الصوت الواحد */
        const val MAX_TTS_CHARS = 2500

        // (Build 52: الاستكمال — ملفات توليد الصوت الناقص في filesDir.)
        const val PARTIAL_PCM_FILE = "partial-speech.pcm"
        const val PARTIAL_STATE_FILE = "partial-speech.json"

        /** اسم المزوّد للعرض في الواجهة ورسائل الحالة. */
        fun providerDisplayName(provider: String): String = when (provider) {
            "auto" -> "تلقائي"
            "gemini" -> "Gemini"
            "groq" -> "Groq"
            "deepgram" -> "Deepgram"
            "azure" -> "Azure"
            "elevenlabs" -> "ElevenLabs"
            "cartesia" -> "Cartesia"
            "edge" -> "Edge TTS"
            "voicetut" -> "VoiceTuT"
            // (Build 60: الصوت من غير نت — فصحى بلكنة أردنية، مش مصري.)
            "offline" -> "من غير نت (فصحى)"
            "system" -> "صوت النظام"
            else -> provider
        }

        /** اسم الصوت الفعلي للعرض — لازم يطابق المزوّد اللي ولّد الصوت فعلاً،
         *  مش الصوت المختار في الإعدادات. (Build 65: كان بيعرض «Charon» حتى
         *  لما الصوت طالع من Piper من غير نت، لأن الاسم كان بيتقرأ من الإعدادات.) */
        fun actualVoiceDisplayName(
            provider: String,
            voiceName: String,
            gender: String,
            voiceTutSpeaker: String = ""
        ): String = when (provider) {
            "offline" -> "ميرو (Piper — فصحى)"
            "system" -> "صوت النظام"
            "edge" -> if (gender == "male") "شاكر (Edge)" else "سلمى (Edge)"
            "azure" -> if (gender == "male") "شاكر (Azure)" else "سلمى (Azure)"
            "voicetut" -> VoiceTutTts.arabicNameOfSpeaker(
                VoiceTutTts.resolveSpeaker(voiceTutSpeaker, gender)
            ) + " (VoiceTuT)"
            "elevenlabs" -> if (gender == "male") "ElevenLabs (راجل)" else "ElevenLabs (ست)"
            "cartesia" -> if (gender == "male") "Cartesia (راجل)" else "Cartesia (ست)"
            else -> voiceName.ifBlank { "Kore" }
        }

        /** كل الأصوات الرسمية الـ 30 مع وصفها الموثّق */
        val ALL_VOICES: List<Pair<String, String>> = listOf(
            "Kore" to "واضح وثابت",
            "Charon" to "معلوماتي وهادئ",
            "Fenrir" to "حماسي وعميق",
            "Puck" to "نشيط ومرح",
            "Aoede" to "دافئ ولحني",
            "Leda" to "شاب وواضح",
            "Orus" to "ثابت ومتزن",
            "Zephyr" to "مشرق وواضح",
            "Sulafat" to "دافئ وهادئ",
            "Gacrux" to "ناضج وعميق",
            "Autonoe" to "مشرق",
            "Callirrhoe" to "هادئ وسلس",
            "Enceladus" to "خافت وعميق",
            "Iapetus" to "واضح",
            "Umbriel" to "هادئ وسلس",
            "Algieba" to "ناعم",
            "Despina" to "ناعم",
            "Erinome" to "واضح",
            "Algenib" to "خشن ومميز",
            "Rasalgethi" to "معلوماتي",
            "Laomedeia" to "نشيط",
            "Achernar" to "ناعم وهادئ",
            "Alnilam" to "ثابت",
            "Schedar" to "متزن",
            "Pulcherrima" to "واثق",
            "Achird" to "ودود",
            "Zubenelgenubi" to "عادي وطبيعي",
            "Vindemiatrix" to "لطيف",
            "Sadachbia" to "حيوي",
            "Sadaltager" to "مثقف وواثق"
        )

        val FEMALE_VOICES = listOf("Kore", "Aoede", "Leda", "Zephyr", "Sulafat")
        val MALE_VOICES = listOf("Charon", "Fenrir", "Puck", "Orus", "Gacrux")
    }

    // ---------------- اختبار المفتاح ----------------

    suspend fun testKey(apiKey: String): Boolean {
        return try {
            val resp = withContext(Dispatchers.IO) { api.listModels(apiKey) }
            resp.isSuccessful
        } catch (e: Exception) {
            false
        }
    }

    // ---------------- اختبار مفاتيح البدائل (نقطة تحقق رخيصة — من غير استهلاك رصيد) ----------------

    /** (Build 56) يجرّب نفس الطلب بمفاتيح المزوّد واحد ورا التاني؛
     *  يبدّل للمفتاح التاني بس لو الفشل من النوع اللي يستاهل التبديل
     *  (ليمت/ضغط/رصيد/خطأ سيرفر — شوف isFallbackFailure). فشل من نوع تاني
     *  (مفتاح غلط مثلاً) بيطلع فورًا من غير ما يجرّب المفتاح التاني.
     *  مهلة الطلب (TimeoutCancellationException) بتتعامل كفشل يستاهل التبديل،
     *  لكن إلغاء المستخدم (CancellationException) بيعدّي زي ما هو. */
    private suspend fun <T> tryKeys(keys: List<String>, block: suspend (String) -> T): T {
        var lastFailure: Exception? = null
        for (key in keys) {
            try {
                return block(key)
            } catch (e: TimeoutCancellationException) {
                lastFailure = ProviderFailureException("المزوّد مردّش في الوقت — بنجرّب المفتاح التاني…")
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                if (!isFallbackFailure(e)) throw e
                lastFailure = e
            }
        }
        throw lastFailure ?: IllegalStateException("مفيش مفتاح متاح.")
    }

    /** اختبار مفتاح OpenRouter — GET /v1/key بيرجع معلومات المفتاح وبيحتاج مصادقة،
     *  فـ 401 يعني المفتاح غلط. (Build 56) */
    suspend fun testOpenRouterKey(key: String): Result<Unit> {
        if (key.isBlank()) return Result.failure(IllegalStateException("حط مفتاح OpenRouter الأول."))
        return testKeyEndpoint(OPENROUTER_KEY_URL, mapOf("Authorization" to "Bearer $key"))
    }

    suspend fun testGroqKey(key: String): Result<Unit> {
        if (key.isBlank()) return Result.failure(IllegalStateException("حط مفتاح Groq الأول."))
        return testKeyEndpoint(GROQ_MODELS_URL, mapOf("Authorization" to "Bearer $key"))
    }

    suspend fun testAzureKey(key: String, region: String): Result<Unit> {
        if (key.isBlank()) return Result.failure(IllegalStateException("حط مفتاح Azure الأول."))
        val host = region.ifBlank { "westeurope" }
        return testKeyEndpoint(
            "https://$host.tts.speech.microsoft.com/cognitiveservices/voices/list",
            mapOf("Ocp-Apim-Subscription-Key" to key),
            badKeyMessage = "المفتاح غلط أو المنطقة غلط — اتأكد من الاتنين من الإعدادات."
        )
    }

    suspend fun testDeepgramKey(key: String): Result<Unit> {
        if (key.isBlank()) return Result.failure(IllegalStateException("حط مفتاح Deepgram الأول."))
        return testKeyEndpoint(DEEPGRAM_PROJECTS_URL, mapOf("Authorization" to "Token $key"))
    }

    suspend fun testElevenLabsKey(key: String): Result<Unit> {
        if (key.isBlank()) return Result.failure(IllegalStateException("حط مفتاح ElevenLabs الأول."))
        return testKeyEndpoint(ELEVENLABS_USER_URL, mapOf("xi-api-key" to key))
    }

    /** رصيد ElevenLabs الحقيقي من السيرفر (Build 54) — GET /v1/user بيرجع
     *  subscription.character_count (المستهلك) و character_limit (الليمت الشهري).
     *  ده الرصيد الحقيقي مش عدّاد محلي: لو المفتاح اتستخدم برّه البرنامج، الرقم هنا
     *  هيوريه. أي فشل (مفتاح غلط / مفيش نت) بيرجع Result.failure من غير ما يقتل الشاشة. */
    data class ElevenLabsBalance(val used: Int, val limit: Int) {
        val remaining: Int get() = UsageStore.remaining(limit, used)
    }

    suspend fun fetchElevenLabsBalance(key: String): Result<ElevenLabsBalance> {
        if (key.isBlank()) return Result.failure(IllegalStateException("حط مفتاح ElevenLabs الأول."))
        return try {
            val request = Request.Builder()
                .url(ELEVENLABS_USER_URL)
                .addHeader("xi-api-key", key.trim())
                .get()
                .build()
            val pair = withTimeoutOrNull(30_000) {
                withContext(Dispatchers.IO) {
                    http.newCall(request).executeCancellable().use { resp ->
                        if (!resp.isSuccessful) return@use null
                        val json = JSONObject(resp.body?.string().orEmpty())
                        val sub = json.optJSONObject("subscription") ?: return@use null
                        UsageStore.parseBalancePair(
                            sub.optInt("character_count", -1),
                            sub.optInt("character_limit", -1)
                        )
                    }
                }
            } ?: return Result.failure(IllegalStateException("تعذّر جلب الرصيد"))
            Result.success(ElevenLabsBalance(pair.first, pair.second))
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            Result.failure(IllegalStateException("تعذّر جلب الرصيد"))
        }
    }

    suspend fun testCartesiaKey(key: String): Result<Unit> {
        if (key.isBlank()) return Result.failure(IllegalStateException("حط مفتاح Cartesia الأول."))
        return testKeyEndpoint(
            CARTESIA_VOICES_URL,
            mapOf("X-API-Key" to key, "Cartesia-Version" to CARTESIA_API_VERSION)
        )
    }

    /** اختبار مفتاح OCR.space بقراءة صورة صغيرة مولّدة (نص "ABC 123" على خلفية بيضاء).
     * OCR.space مفيهوش صفحة فحص مجانية، فالاختبار قراءة حقيقية — بتستهلك قراءة واحدة من الـ 25 ألف في الشهر. */
    suspend fun testOcrSpaceKey(key: String): Result<Unit> {
        if (key.isBlank()) return Result.failure(IllegalStateException("حط مفتاح OCR.space الأول."))
        return try {
            val bitmap = Bitmap.createBitmap(400, 120, Bitmap.Config.ARGB_8888)
            val canvas = android.graphics.Canvas(bitmap)
            canvas.drawColor(android.graphics.Color.WHITE)
            val paint = android.graphics.Paint().apply {
                color = android.graphics.Color.BLACK
                textSize = 48f
                isAntiAlias = true
            }
            canvas.drawText("ABC 123", 20f, 75f, paint)
            val text = ocrWithOcrSpace(bitmap, key.trim())
            if (text.isNotBlank()) Result.success(Unit)
            else Result.failure(IllegalStateException("الخدمة ردّت بس من غير نص — جرّب تاني"))
        } catch (e: Exception) {
            if (e is CancellationException) throw e
            Result.failure(e)
        }
    }

    /** فحص سريع لمفتاح عبر GET — المفتاح الغلط (401/403) رسالته غير رسالة الخدمة المشغولة (429/503). */
    private suspend fun testKeyEndpoint(
        url: String,
        headers: Map<String, String>,
        badKeyMessage: String = "المفتاح غلط — اتأكد من نسخه صح من الإعدادات."
    ): Result<Unit> {
        val builder = Request.Builder().url(url).get()
        headers.forEach { (name, value) -> builder.addHeader(name, value) }
        return try {
            withContext(Dispatchers.IO) {
                http.newCall(builder.build()).executeCancellable().use { resp ->
                    when {
                        resp.isSuccessful -> Result.success(Unit)
                        resp.code == 401 || resp.code == 403 -> Result.failure(IllegalStateException(badKeyMessage))
                        resp.code == 402 -> Result.failure(IllegalStateException("رصيد الخدمة خلص."))
                        resp.code == 429 || resp.code == 503 -> Result.failure(IllegalStateException("الخدمة مشغولة دلوقتي — جرّب تاني بعد شوية."))
                        else -> Result.failure(IllegalStateException("خطأ من الخدمة (${resp.code})"))
                    }
                }
            }
        } catch (e: Exception) {
            Result.failure(IllegalStateException("مفيش اتصال بالإنترنت — اتأكد من الشبكة وجرّب تاني."))
        }
    }

    // ---------------- التفريغ ----------------

    suspend fun transcribe(
        source: File,
        mimeType: String,
        apiKey: String,
        onStatus: (String) -> Unit,
        groqApiKey: String = "",
        deepgramApiKey: String = "",
        // المزود المختار يدويًا من الإعدادات ("auto" أو اسم مزود) — يتجرب الأول.
        transcriptionProvider: String = "auto",
        // تقدّم التفريغ: الجزء الحالي (يبدأ من 1) من إجمالي الأجزاء — للسيرفس والإشعار.
        onProgress: ((currentSegment: Int, totalSegments: Int) -> Unit)? = null,
        // المزوّد اللي شغال دلوقتي (Gemini/Groq/Deepgram) — للعرض في الواجهة.
        onProvider: ((String) -> Unit)? = null,
        // (Build 56: المفتاح التاني لكل مزود — بيتجرّب لو الأول خلّص ليمته.)
        apiKey2: String = "",
        groqApiKey2: String = "",
        deepgramApiKey2: String = "",
        // (Build 60: حزمة "من غير نت" مفعّلة من الإعدادات ولا لأ.)
        offlineEnabled: Boolean = false,
        // (Build 66: بيتنده لما التفريغ من غير نت يشتغل — بالمحرك اللي فرّغ
        // فعلاً ("fastconformer" أو "whisper") ولو اتبدّل للبديل وسببه،
        // عشان الواجهة تبيّن ده للمستخدم بدل التبديل الصامت.)
        onOfflineEngine: ((engine: String, usedFallback: Boolean, reason: String?) -> Unit)? = null,
        // (Build 67: بيتنده مع المحرك — بتشخيص فلتر الكلام: عدد مقاطع
        // الكلام اللي الفلتر لقاها، وإجمالي مدة الكلام بالثواني، ولو
        // الفلتر مالقاش كلام وفرّغنا بنوافذ ثابتة — للعرض في الواجهة.)
        onOfflineDiagnostics: ((OfflinePack.OfflineDiagnostics) -> Unit)? = null
    ): Result<String> {
        val baseSttOrder = orderedProviders(
            transcriptionProvider,
            // (Build 60: التفريغ من غير نت بديل أخير تلقائي — بعد Gemini وGroq وDeepgram —
            // لو الحزمة مفعّلة ومتحمّلة. بيشتغل حتى لو مفيش مفاتيح أصلاً.)
            listOf("gemini", "groq", "deepgram", "offline")
        ) { provider ->
            when (provider) {
                "gemini" -> apiKey.isNotBlank() || apiKey2.isNotBlank()
                "groq" -> groqApiKey.isNotBlank() || groqApiKey2.isNotBlank()
                "deepgram" -> deepgramApiKey.isNotBlank() || deepgramApiKey2.isNotBlank()
                "offline" -> offlineEnabled && offlinePack.isUsable()
                else -> false
            }
        }
        // (Build 65: مفيش نت والحزمة جاهزة = التفريغ من غير نت أولاً، مش بديل
        // أخير بعد ما السحابة تفشل — السحابة مش هتشتغل من غير نت أصلاً.)
        val sttOrder = if (!isOnline() && offlineEnabled && offlinePack.isUsable()) {
            listOf("offline")
        } else {
            baseSttOrder
        }
        if (sttOrder.isEmpty()) {
            return Result.failure(IllegalStateException("لا يوجد مفتاح — أدخل مفتاح Gemini من الإعدادات أولاً."))
        }
        return try {
            onStatus("بنجهّز الملف…")
            var audioFile = source
            // الملفات اللي اسمها غريب من غير امتداد (زي mp4.339206) نوعها بيطلع "application/octet-stream" —
            // نكشف نوعها من المحتوى نفسه، عشان استخراج الصوت والرفع يشتغلوا صح.
            var audioMime = mimeType
            if (audioMime == "application/octet-stream") {
                AudioUtils.probeMimeType(source)?.let { audioMime = it }
            }
            // نوع الملف الأصلي (بعد الكشف من المحتوى) — بيتبعت لـ Groq و Deepgram مع الملف الأصلي نفسه.
            val sourceMime = audioMime
            if (audioMime.startsWith("video/")) {
                onStatus("بنستخرج الصوت من الفيديو…")
                val extracted = AudioUtils.extractAudioTrack(source, context.cacheDir)
                if (extracted != null) {
                    audioFile = extracted
                    audioMime = "audio/mp4"
                }
            }
            val duration = AudioUtils.getDurationMs(audioFile)
            val segments: List<File> = if (duration > MAX_SEGMENT_MS) {
                onStatus("الملف طويل — بنقسّمه لأجزاء…")
                AudioUtils.splitAudioTrack(audioFile, MAX_SEGMENT_MS, context.cacheDir)
                    ?: return Result.failure(
                        IllegalStateException("الملف أطول من ساعة ومش قادر أقسّمه — قسّمه لأجزاء أقل من ساعة وجرّب تاني.")
                    )
            } else {
                listOf(audioFile)
            }

            val out = StringBuilder()
            for ((i, seg) in segments.withIndex()) {
                onProgress?.invoke(i + 1, segments.size)
                val text = transcribeSegmentWithChain(
                    seg, audioMime, i + 1, segments.size,
                    apiKey, groqApiKey, deepgramApiKey,
                    sttOrder, onStatus, onProvider,
                    // للملف الكامل (جزء واحد) نبعت الملف الأصلي لـ Groq و Deepgram —
                    // هما بيفكّوا ترميزه على سيرفرهم، فلو الصوت المستخرج عندنا فيه مشكلة، الأصلي يشتغل.
                    originalFile = if (segments.size == 1) source else null,
                    originalMime = sourceMime,
                    // (Build 56: المفتاح التاني لكل مزود.)
                    apiKey2 = apiKey2,
                    groqApiKey2 = groqApiKey2,
                    deepgramApiKey2 = deepgramApiKey2,
                    // (Build 60: حزمة "من غير نت".)
                    offlineEnabled = offlineEnabled,
                    // (Build 66: المحرك اللي فرّغ فعلاً — للعرض في الواجهة.)
                    onOfflineEngine = onOfflineEngine,
                    // (Build 67: تشخيص فلتر الكلام — للعرض في الواجهة.)
                    onOfflineDiagnostics = onOfflineDiagnostics
                )
                out.append(text).append("\n")
            }
            Result.success(out.toString().trim())
        } catch (e: CreditExhaustedException) {
            Result.failure(IllegalStateException(e.message ?: "رصيد الخدمة خلص."))
        } catch (e: RateLimitException) {
            val msg = if (e is ServiceOverloadedException) {
                "Gemini مشغول دلوقتي من كتر الطلب — استنى شوية وجرّب تاني."
            } else {
                "وصلت للحد المجاني — استنى دقيقة وجرّب تاني، أو كمّل بكرة."
            }
            Result.failure(IllegalStateException(msg))
        } catch (e: Exception) {
            // الإلغاء مش خطأ — لازم يعدّي زي ما هو عشان السيرفس يوقف من غير رسالة خطأ.
            if (e is CancellationException) throw e
            Result.failure(
                IllegalStateException("حصلت مشكلة أثناء التفريغ: ${e.message ?: "خطأ غير معروف"}")
            )
        }
    }

    /** تفريغ جزء واحد بسلسلة المزودين بالترتيب: المختار أولاً، وبعده الباقي. */
    private suspend fun transcribeSegmentWithChain(
        seg: File,
        audioMime: String,
        segmentIndex: Int,
        totalSegments: Int,
        apiKey: String,
        groqApiKey: String,
        deepgramApiKey: String,
        order: List<String>,
        onStatus: (String) -> Unit,
        onProvider: ((String) -> Unit)? = null,
        // الملف الأصلي ونوعه — لـ Groq و Deepgram بس، لما التفريغ كله جزء واحد.
        originalFile: File? = null,
        originalMime: String = "",
        // (Build 56: المفتاح التاني لكل مزود.)
        apiKey2: String = "",
        groqApiKey2: String = "",
        deepgramApiKey2: String = "",
        // (Build 60: حزمة "من غير نت".)
        offlineEnabled: Boolean = false,
        // (Build 66: المحرك اللي فرّغ فعلاً — للعرض في الواجهة.)
        onOfflineEngine: ((engine: String, usedFallback: Boolean, reason: String?) -> Unit)? = null,
        // (Build 67: تشخيص فلتر الكلام — للعرض في الواجهة.)
        onOfflineDiagnostics: ((OfflinePack.OfflineDiagnostics) -> Unit)? = null
    ): String {
        var lastFailure: Exception? = null
        var fromName = ""
        for (provider in order) {
            try {
                if (lastFailure != null) {
                    onStatus(fallbackStatus(lastFailure, fromName, providerDisplayName(provider)))
                }
                onProvider?.invoke(provider)
                return when (provider) {
                    "gemini" -> {
                        onStatus("بنرفع الجزء $segmentIndex من $totalSegments…")
                        // (Build 56: لو المفتاح الأول خلّص ليمته، نفس الجزء يتجرّب بالمفتاح التاني
                        // قبل ما ننقل لـ Groq — الرفع والانتظار والتفريغ كلهم بالمفتاح التاني،
                        // لأن الملف المرفوع بالمفتاح الأول مش متاح للمفتاح التاني.)
                        tryKeys(keysFor(apiKey, apiKey2)) { key ->
                            val fileName = uploadFile(seg, audioMime, key)
                            onStatus("بنستنى تجهيز الجزء $segmentIndex…")
                            waitForFileActive(fileName, key)
                            onStatus("بنفرّغ الجزء $segmentIndex من $totalSegments…")
                            // لو Gemini هو المزود الوحيد المتاح، نعيد المحاولة مرة بعد 65 ثانية (السلوك الحالي).
                            if (order.size == 1) transcribeFileWithRetry(fileName, audioMime, key)
                            else transcribeFile(fileName, audioMime, key)
                        }
                    }
                    "groq" -> {
                        if (lastFailure == null) onStatus("بنفرّغ الجزء $segmentIndex من $totalSegments مع Groq…")
                        tryKeys(keysFor(groqApiKey, groqApiKey2)) { key ->
                            transcribeWithGroq(
                                originalFile ?: seg,
                                if (originalFile != null) originalMime else audioMime,
                                key
                            )
                        }
                    }
                    "deepgram" -> {
                        if (lastFailure == null) onStatus("بنفرّغ الجزء $segmentIndex من $totalSegments مع Deepgram…")
                        tryKeys(keysFor(deepgramApiKey, deepgramApiKey2)) { key ->
                            transcribeWithDeepgram(
                                originalFile ?: seg,
                                if (originalFile != null) originalMime else audioMime,
                                key
                            )
                        }
                    }
                    // (Build 60: التفريغ من غير نت — Whisper على الموبايل نفسه.
                    // بيشتغل من غير إنترنت ومن غير مفاتيح، بس أبطأ وأقل دقة من Gemini.)
                    // (Build 66: النتيجة فيها المحرك اللي فرّغ فعلاً — بنبلّغ الواجهة
                    // بيه، ولو FastConformer وقع وكمّلنا بـ Whisper بيتبيّن ده.)
                    "offline" -> {
                        if (lastFailure == null) onStatus("بنفرّغ الجزء $segmentIndex من $totalSegments من غير نت…")
                        try {
                            val result = offlinePack.transcribeFile(seg)
                            onOfflineEngine?.invoke(result.engine, result.usedFallback, result.fallbackReason)
                            onOfflineDiagnostics?.invoke(
                                OfflinePack.OfflineDiagnostics(
                                    engine = result.engine,
                                    vadSegments = result.vadSegments,
                                    vadSpeechSeconds = result.vadSpeechSeconds,
                                    vadEmptyFallback = result.vadEmptyFallback,
                                    audioRms = result.audioRms,
                                    totalDurationSeconds = result.totalDurationSeconds,
                                    windowsTried = result.windowsTried,
                                    usedFallback = result.usedFallback,
                                    fallbackReason = result.fallbackReason
                                )
                            )
                            result.text
                        } catch (e: OfflinePack.OfflineTranscriptionFailure) {
                            // (Build 68: التشخيص بيتبعت للواجهة حتى لما التفريغ
                            // يفشل — قبل كده الكولباك كان بيتنادى بس بعد
                            // النجاح، فالشاشة كانت بتخفي التشخيص في حالة
                            // الفشل بالظبط، وهي الحالة اللي محتاجاه.)
                            onOfflineEngine?.invoke(e.diagnostics.engine, e.diagnostics.usedFallback, e.diagnostics.fallbackReason)
                            onOfflineDiagnostics?.invoke(e.diagnostics)
                            throw e
                        }
                    }
                    else -> continue
                }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                if (!isFallbackFailure(e)) throw e
                lastFailure = e
                fromName = providerDisplayName(provider)
            }
        }
        throw lastFailure ?: IllegalStateException("مفيش مزود تفريغ متاح.")
    }

    private suspend fun transcribeFileWithRetry(
        fileName: String,
        mimeType: String,
        apiKey: String
    ): String {
        var attempt = 0
        while (true) {
            attempt++
            try {
                return transcribeFile(fileName, mimeType, apiKey)
            } catch (e: RateLimitException) {
                if (attempt >= 2) throw e
                delay(65_000)
            } catch (e: ProviderFailureException) {
                if (attempt >= 2) throw e
                delay(65_000)
            }
        }
    }

    private suspend fun transcribeFile(fileName: String, mimeType: String, apiKey: String): String {
        // حسب توثيق Google الرسمي لموديل gemini-3.5-transcribe:
        // الطلب يحتوي على ملف الصوت فقط، بدون أي نص إضافي وبدون generationConfig.
        // لازم الرابط الكامل للملف، مش الاسم المختصر "files/..." — الخدمة بترفض الاسم المختصر.
        val body = GenerateRequest(
            contents = listOf(
                Content(
                    parts = listOf(
                        Part(fileData = FileData(mimeType, "https://generativelanguage.googleapis.com/v1beta/files/$fileName"))
                    )
                )
            )
        )
        val resp = withContext(Dispatchers.IO) {
            api.generateContent(TRANSCRIBE_MODEL, apiKey, body)
        }
        if (resp.code() == 429) throw RateLimitException()
        if (resp.code() == 503) throw ServiceOverloadedException()
        if (!resp.isSuccessful) {
            throwServiceError("خطأ من الخدمة", resp.code(), serviceErrorDetail(resp))
        }
        val text = resp.body()?.candidates?.firstOrNull()?.content?.parts
            ?.mapNotNull { it.text }
            ?.joinToString("") ?: ""
        if (text.isBlank()) {
            throw IllegalStateException("الخدمة رجّعت نص فاضي — جرّب تاني أو قسّم الملف.")
        }
        // (Build 54: الاستهلاك — طلب تفريغ ناجح واحد (حتى إعادة المحاولة بتتعدّ،
        // دي طلبات حقيقية على الليمت اليومي).)
        usage.recordGeminiTranscription()
        return text
    }

    /**
     * يفرّغ فيديو يوتيوب من غير كابشن — Gemini بيسمع الفيديو نفسه من اللينك (لازم يكون عام، لحد 90 دقيقة تقريبًا).
     * بيستخدم generateContent مع fileData فيه لينك اليوتيوب، من غير تحميل الفيديو وبدون كابشن.
     * بيرمي IllegalStateException برسالة عربية جاهزة للعرض لو فشل (مشغول / مش متاح / مقدرش يفرّغه).
     */
    suspend fun transcribeYouTubeByListening(videoUrl: String, apiKey: String, apiKey2: String = ""): String {
        val json = gson.toJson(
            GenerateRequest(
                contents = listOf(
                    Content(
                        parts = listOf(
                            Part(fileData = FileData("video/mp4", videoUrl)),
                            Part(text = "فرّغ كل الكلام اللي اتقال في الفيديو ده حرفيًا بنفس اللغة اللي اتقالت بيها، من غير تلخيص أو إضافة أو ترجمة، واكتب النص بس من غير أي كلام تاني.")
                        )
                    )
                ),
                generationConfig = GenerationConfig(maxOutputTokens = 32768)
            )
        )
        // (Build 56: لو المفتاح الأول خلّص ليمته أو Gemini مشغول، نفس الفيديو يتجرّب بالمفتاح التاني.)
        return try {
            tryKeys(keysFor(apiKey, apiKey2)) { key ->
                val request = Request.Builder()
                    .url("https://generativelanguage.googleapis.com/v1beta/models/$TEXT_MODEL:generateContent?key=$key")
                    .post(json.toRequestBody("application/json".toMediaType()))
                    .build()
                try {
                    withTimeout(300_000) {
                        withContext(Dispatchers.IO) {
                            listenHttp.newCall(request).executeCancellable().use { resp ->
                                if (resp.code == 429) throw RateLimitException()
                                if (resp.code == 503) throw ServiceOverloadedException()
                                if (resp.code == 400) {
                                    throw IllegalStateException("الفيديو ده مش متاح للاستماع — اتأكد إنه فيديو عام ولينكه صح.")
                                }
                                if (!resp.isSuccessful) {
                                    throwServiceError("خطأ من Gemini", resp.code, okHttpErrorDetail(resp))
                                }
                                val bodyString = resp.body?.string()
                                    ?: throw IllegalStateException("Gemini مقدرش يفرّغ الفيديو ده — جرّب فيديو تاني.")
                                val text = gson.fromJson(bodyString, GenerateResponse::class.java)
                                    .candidates?.firstOrNull()?.content?.parts
                                    ?.mapNotNull { it.text }
                                    ?.joinToString("")?.trim().orEmpty()
                                if (text.isBlank()) {
                                    throw IllegalStateException("Gemini مقدرش يفرّغ الفيديو ده — ممكن يكون محمي أو من غير صوت. جرّب فيديو تاني.")
                                }
                                // (Build 54: الاستهلاك — استماع ناجح لفيديو يوتيوب = طلب تفريغ واحد.)
                                usage.recordGeminiTranscription()
                                text
                            }
                        }
                    }
                } catch (e: TimeoutCancellationException) {
                    throw IllegalStateException("الفيديو طويل وGemini لسه بيسمعه — جرّب فيديو أقصر أو جرّب تاني بعد شوية.")
                }
            }
        } catch (e: RateLimitException) {
            throw IllegalStateException("Gemini مشغول دلوقتي — جرّب تاني بعد شوية.")
        }
    }

    /** يقرأ رسالة الخطأ الحقيقية من رد الخدمة (أول 300 حرف) عشان تظهر للمستخدم. */
    private fun serviceErrorDetail(resp: Response<*>): String {
        val detail = try {
            resp.errorBody()?.string()?.trim().orEmpty()
        } catch (e: Exception) {
            ""
        }
        return if (detail.isBlank()) "" else ": ${detail.take(300)}"
    }

    /** نفس الفكرة لردود OkHttp (Groq/Deepgram/Azure/ElevenLabs/Cartesia والرفع) — من غيرها رسالة الخطأ الحقيقية من الخدمة بتضيع. */
    private fun okHttpErrorDetail(resp: okhttp3.Response): String {
        val detail = try {
            resp.body?.string()?.trim().orEmpty()
        } catch (e: Exception) {
            ""
        }
        return if (detail.isBlank()) "" else ": ${detail.take(300)}"
    }

    private suspend fun uploadFile(file: File, mimeType: String, apiKey: String): String {
        val boundary = "memo-voice-${System.currentTimeMillis()}"
        val metadata = "{\"file\":{\"displayName\":\"${file.name}\"}}"
        val body = MultipartBody.Builder(boundary)
            .setType("multipart/related".toMediaType())
            .addPart(metadata.toRequestBody("application/json".toMediaType()))
            .addPart(file.asRequestBody(mimeType.toMediaType()))
            .build()
        val request = Request.Builder()
            .url("https://generativelanguage.googleapis.com/upload/v1beta/files?key=$apiKey")
            .addHeader("X-Goog-Upload-Protocol", "multipart")
            .post(body)
            .build()
        return withContext(Dispatchers.IO) {
            http.newCall(request).executeCancellable().use { resp ->
                if (resp.code == 429) throw RateLimitException()
                if (!resp.isSuccessful) {
                    throwServiceError("فشل رفع الملف", resp.code, okHttpErrorDetail(resp))
                }
                val parsed = gson.fromJson(resp.body?.string(), FileUploadResponse::class.java)
                val name = parsed.file?.name
                    ?: throw IllegalStateException("الرفع رجّع رد غير مفهوم")
                name.removePrefix("files/")
            }
        }
    }

    private suspend fun waitForFileActive(fileName: String, apiKey: String) {
        repeat(30) {
            val resp = withContext(Dispatchers.IO) { api.getFile(fileName, apiKey) }
            when (resp.body()?.state) {
                "ACTIVE" -> return
                "FAILED" -> throw ProviderFailureException("الملف اترفض من الخدمة")
            }
            delay(3000)
        }
        throw ProviderFailureException("الملف لسه مش جاهز — جرّب تاني بعد شوية.")
    }

    // ---------------- تحويل النص إلى صوت ----------------

    /**
     * يشغّل مهمة لكل عنصر (بحد أقصى للتوازي حسب ما يمرره المنادي)
     * مع الحفاظ على ترتيب النتائج زي ترتيب العناصر الأصلية.
     * لو أي مهمة فشلت، باقي مهام نفس الدفعة بتتلغي والخطأ بيطلع زي السلوك المتتابع.
     * (Build 52: مقاطع الصوت بتتولد واحد ورا التاني — Gemini المجاني بيسمح بـ 3 طلبات بس في الدقيقة.)
     */
    private suspend fun <T, R> runParallelOrdered(
        items: List<T>,
        maxParallel: Int,
        block: suspend (T) -> R
    ): List<R> {
        val results = arrayOfNulls<Any?>(items.size)
        for (window in items.withIndex().chunked(maxParallel)) {
            coroutineScope {
                window.map { (index, item) ->
                    async { results[index] = block(item) }
                }.awaitAll()
            }
        }
        @Suppress("UNCHECKED_CAST")
        return results.map { it as R }
    }

    // ---------------- استكمال توليد الصوت (Build 52) ----------------
    // لما توليد الصوت يوقف في النص (ليمت مجاني/إلغاء)، المقاطع اللي اتولدت بتتحفظ
    // (صوت خام + حالة) في filesDir عشان تكمّل من نفس المكان بكرة — مش من الأول.
    // filesDir مش cacheDir عشان الحالة تعيش لبكرة حتى لو النظام نضّف الكاش.
    /** حالة توليد صوت ناقص — النص الأصلي + اللي اتولد منه + إعدادات الصوت وقتها. */
    data class SpeechPartial(
        val text: String,
        val completed: Int,
        val total: Int,
        val voiceName: String,
        val languageCode: String,
        val style: String,
        val gender: String,
        val podcastScript: String? = null,
        val updatedAt: Long = 0L
    )

    /** يقرأ حالة الاستكمال المحفوظة — null لو مفيش توليد ناقص. */
    fun loadSpeechPartial(): SpeechPartial? {
        return try {
            val stateFile = File(context.filesDir, PARTIAL_STATE_FILE)
            val pcmFile = File(context.filesDir, PARTIAL_PCM_FILE)
            if (!stateFile.exists() || !pcmFile.exists() || pcmFile.length() == 0L) return null
            val json = JSONObject(stateFile.readText())
            val completed = json.optInt("completed", 0)
            val total = json.optInt("total", 0)
            val text = json.optString("text", "")
            if (text.isBlank() || total <= 0 || completed <= 0 || completed >= total) return null
            SpeechPartial(
                text = text,
                completed = completed,
                total = total,
                voiceName = json.optString("voiceName", ""),
                languageCode = json.optString("languageCode", "ar-EG"),
                style = json.optString("style", "normal"),
                gender = json.optString("gender", "female"),
                podcastScript = json.optString("podcastScript", "").ifBlank { null },
                updatedAt = json.optLong("updatedAt", 0L)
            )
        } catch (e: Exception) {
            null
        }
    }

    /** الصوت الخام المحفوظ للمقاطع المولّدة — null لو مفيش. */
    fun loadSpeechPartialPcm(): ByteArray? {
        return try {
            val file = File(context.filesDir, PARTIAL_PCM_FILE)
            if (file.exists() && file.length() > 0) file.readBytes() else null
        } catch (e: Exception) {
            null
        }
    }

    /** طول ملف المقاطع المحفوظ بالبايت — للتشغيل المباشر (بيعرف لو مقطع جديد نزل). (Build 57) */
    fun partialPcmLength(): Long {
        return try {
            val file = File(context.filesDir, PARTIAL_PCM_FILE)
            if (file.exists()) file.length() else 0L
        } catch (e: Exception) {
            0L
        }
    }

    /** بايتات المقاطع المحفوظ من أول `offset` — null لو مفيش جديد. (Build 57) */
    fun loadSpeechPartialPcmSince(offset: Long): ByteArray? {
        return try {
            val file = File(context.filesDir, PARTIAL_PCM_FILE)
            if (!file.exists() || file.length() <= 0) return null
            val from = offset.coerceIn(0L, file.length())
            if (from >= file.length()) return null
            java.io.FileInputStream(file).use { input ->
                var skipped = 0L
                while (skipped < from) {
                    val s = input.skip(from - skipped)
                    if (s <= 0) break
                    skipped += s
                }
                input.readBytes()
            }.takeIf { it.isNotEmpty() }
        } catch (e: Exception) {
            null
        }
    }

    /** يمسح حالة الاستكمال (بعد نجاح التوليد أو بدء نص جديد). */
    fun clearSpeechPartial() {
        try { File(context.filesDir, PARTIAL_PCM_FILE).delete() } catch (ignored: Exception) { }
        try { File(context.filesDir, PARTIAL_STATE_FILE).delete() } catch (ignored: Exception) { }
    }

    /** يحفظ تقدّم التوليد بعد كل مقطع ناجح: يضيف صوته للملف المحفوظ ويحدّث الحالة. */
    private fun appendSpeechPartial(state: SpeechPartial, chunkBytes: ByteArray) {
        try {
            File(context.filesDir, PARTIAL_PCM_FILE).appendBytes(chunkBytes)
            val json = JSONObject().apply {
                put("text", state.text)
                put("completed", state.completed)
                put("total", state.total)
                put("voiceName", state.voiceName)
                put("languageCode", state.languageCode)
                put("style", state.style)
                put("gender", state.gender)
                put("podcastScript", state.podcastScript ?: "")
                put("updatedAt", System.currentTimeMillis())
            }
            File(context.filesDir, PARTIAL_STATE_FILE).writeText(json.toString())
        } catch (ignored: Exception) {
        }
    }

    suspend fun synthesize(
        text: String,
        voiceName: String,
        languageCode: String,
        style: String,
        apiKey: String,
        onStatus: (String) -> Unit,
        azureApiKey: String = "",
        azureRegion: String = "westeurope",
        elevenLabsApiKey: String = "",
        cartesiaApiKey: String = "",
        gender: String = "female",
        // المزود المختار يدويًا من الإعدادات ("auto" أو اسم مزود) — يتجرب الأول.
        voiceProvider: String = "auto",
        // (Build 59: صوت VoiceTuT المختار — اسم إنجليزي من الـ 19 صوت، أو "" للافتراضي حسب النوع.)
        voiceTutSpeaker: String = "",
        // آخر مزوّد صوت نجح — بيتجرّب الأول في الوضع التلقائي.
        lastWorkingVoiceProvider: String = "",
        // المزوّد اللي شغال دلوقتي — للعرض في الواجهة.
        onProvider: ((String) -> Unit)? = null,
        // يتنده لما مزوّد ينجح في توليد مقطع — عشان يتسجّل كآخر مزوّد شغال.
        onProviderSuccess: ((String) -> Unit)? = null,
        // تقدّم التوليد: المرحلة ("script" لتجهيز الحوار أو "audio" لتوليد الصوت)
        // والمقطع الحالي من إجمالي المقاطع — للسيرفس والإشعار.
        onProgress: ((phase: String, current: Int, total: Int) -> Unit)? = null,
        // (Build 52: الاستكمال — حالة توليد سابق وقف في النص؛ لو موجودة، نكمّل من مكان ما وقفنا.)
        resumeState: SpeechPartial? = null,
        // (Build 53: حجم مقطع الصوت — من الإعدادات، الافتراضي 2500 حرف.)
        ttsChunkChars: Int = MAX_TTS_CHARS,
        // (Build 56: المفتاح التاني لكل مزود — بيتجرّب لو الأول خلّص ليمته.
        // ومفاتيح Groq وOpenRouter لكتابة حوار البودكاست لما Gemini يفشل.)
        apiKey2: String = "",
        elevenLabsApiKey2: String = "",
        cartesiaApiKey2: String = "",
        groqApiKey: String = "",
        groqApiKey2: String = "",
        openRouterApiKey: String = "",
        // (Build 60: حزمة "من غير نت" مفعّلة من الإعدادات ولا لأ.)
        offlineEnabled: Boolean = false
    ): Result<File> {
        // في الوضع التلقائي: المزوّد اللي نجح آخر مرة يتجرّب الأول،
        // وبعده باقي المزوّدين بالترتيب الافتراضي. الاختيار اليدوي يفضل له الأولوية.
        val effectiveVoiceProvider = if (voiceProvider != "auto") voiceProvider
            else if (lastWorkingVoiceProvider in listOf("gemini", "edge", "azure", "elevenlabs", "cartesia")) lastWorkingVoiceProvider
            else "auto"
        val baseVoiceOrder = orderedProviders(
            effectiveVoiceProvider,
            // (Build 53: ترتيب الصوت — Gemini (4 موديلات) وبعدين Edge، وبعدين Azure
            // (لو متظبط — مش متظبط عند ميمو) وبعدين ElevenLabs وCartesia، وآخر بديل صوت النظام.)
            // (Build 58: VoiceTuT يدوي بس — مش في السلسلة التلقائية؛ لما ميمو يختاره
            // يدويًا بيتحط الأول، وبعده باقي المزودين بالترتيب الافتراضي كبدائل.)
            if (effectiveVoiceProvider == "voicetut")
                listOf("voicetut", "gemini", "edge", "azure", "elevenlabs", "cartesia", "system")
            // (Build 60: الصوت من غير نت يدوي بس — مش في السلسلة التلقائية؛ لما ميمو
            // يختاره يدويًا بيتحط الأول، وبعده باقي المزودين بالترتيب الافتراضي كبدائل.)
            else if (effectiveVoiceProvider == "offline")
                listOf("offline", "gemini", "edge", "azure", "elevenlabs", "cartesia", "system")
            else
                listOf("gemini", "edge", "azure", "elevenlabs", "cartesia", "system")
        ) { provider ->
            when (provider) {
                "gemini" -> apiKey.isNotBlank() || apiKey2.isNotBlank()
                "edge" -> true
                // (Build 58: VoiceTuT — صفحة تجربة HuggingFace، من غير مفتاح.)
                "voicetut" -> true
                // (Build 60: الصوت من غير نت — من غير مفتاح، بس لازم الحزمة متحمّلة.)
                "offline" -> offlineEnabled && offlinePack.isUsable()
                "azure" -> azureApiKey.isNotBlank()
                "elevenlabs" -> elevenLabsApiKey.isNotBlank() || elevenLabsApiKey2.isNotBlank()
                "cartesia" -> cartesiaApiKey.isNotBlank() || cartesiaApiKey2.isNotBlank()
                // (Build 52: صوت النظام متاح دائمًا — من غير مفتاح — كبديل أخير.)
                "system" -> true
                else -> false
            }
        }
        // (Build 65: مفيش نت = السحابة مش هتشتغل، فالسلسلة تبقى الحزمة
        // وبعدين صوت النظام بس — من غير ما نضيّع مهلة Gemini على الفاضي.
        // ولو الحزمة مش جاهزة، يفضل صوت النظام لوحده.)
        val voiceOrder = if (!isOnline()) {
            orderedProviders(effectiveVoiceProvider, listOf("offline", "system")) { provider ->
                when (provider) {
                    "offline" -> offlineEnabled && offlinePack.isUsable()
                    "system" -> true
                    else -> false
                }
            }
        } else {
            baseVoiceOrder
        }
        if (voiceOrder.isEmpty()) {
            return Result.failure(IllegalStateException("لا يوجد مفتاح — أدخل مفتاح Gemini من الإعدادات أولاً."))
        }
        // (Build 52: الاستكمال — النص من الحالة المحفوظة لو دي تكملة.)
        val effectiveText = resumeState?.text?.takeIf { it.isNotBlank() } ?: text
        if (resumeState == null) clearSpeechPartial()
        if (effectiveText.isBlank()) {
            return Result.failure(IllegalStateException("مفيش نص — اكتب نص أو استخرجه من ملف أو صورة أولاً."))
        }
        // (Build 66: لو الصوت المختار "من غير نت" والنت موجود، شكّل النص
        // بـ Gemini مرة واحدة قبل التقطيع (متخزّن — نفس النص مبيتشكّلش
        // مرتين) عشان espeak-ng ينطق الحروف صح. أي فشل بيرجع النص الأصلي.)
        val speakText = if (effectiveVoiceProvider == "offline" && isOnline()) {
            diacritizeForOfflineTts(effectiveText, keysFor(apiKey, apiKey2).firstOrNull().orEmpty())
        } else {
            effectiveText
        }
        if (style == "podcast") {
            if (apiKey.isBlank() && apiKey2.isBlank()) {
                return Result.failure(
                    IllegalStateException("البودكاست محتاج مفتاح Gemini عشان يحوّل النص لحوار الأول.")
                )
            }
            return generatePodcast(
                speakText, languageCode, apiKey, onStatus,
                azureApiKey, azureRegion, elevenLabsApiKey, cartesiaApiKey,
                voiceOrder, onProvider, onProgress,
                voiceName = voiceName, gender = gender, resumeState = resumeState,
                ttsChunkChars = ttsChunkChars,
                // (Build 56: المفتاح التاني + بدائل كتابة الحوار.)
                apiKey2 = apiKey2,
                elevenLabsApiKey2 = elevenLabsApiKey2,
                cartesiaApiKey2 = cartesiaApiKey2,
                groqApiKey = groqApiKey,
                groqApiKey2 = groqApiKey2,
                openRouterApiKey = openRouterApiKey,
                // (Build 59 fix: تمرير صوت VoiceTuT المختار للبودكاست.)
                voiceTutSpeaker = voiceTutSpeaker
            )
        }
        return try {
            // (Build 41: ترتيب حي للمزودين داخل نفس التوليد — أول ما مزوّد ينجح في مقطع،
            // باقي المقاطع تجربه الأول بدل ما كل مقطع يضيّع 40 ثانية على مزود واقع.)
            val liveOrder = AtomicReference(voiceOrder)
            val liveOnProviderSuccess: (String) -> Unit = { p ->
                val cur = liveOrder.get()
                if (cur.isNotEmpty() && cur[0] != p) liveOrder.set(listOf(p) + cur.filter { it != p })
                onProviderSuccess?.invoke(p)
            }
            val chunks = splitTextForTts(speakText, style, ttsChunkChars)
            // (Build 52: الاستكمال — لو دي تكملة، نبدأ من المقطع اللي وقفنا عنده
            // مش من الأول؛ ولو الحالة مش مطابقة للنص، نبدأ من الأول.)
            var startIndex = if (resumeState != null && resumeState.total == chunks.size &&
                resumeState.completed in 1 until chunks.size
            ) resumeState.completed else 0
            if (startIndex > 0 && loadSpeechPartialPcm() == null) {
                clearSpeechPartial()
                startIndex = 0
            }
            val remaining = if (startIndex > 0) chunks.subList(startIndex, chunks.size) else chunks
            val pcmAcc = ByteArrayOutputStream()
            if (startIndex > 0) loadSpeechPartialPcm()?.let { pcmAcc.write(it) }
            // (Build 52: المقاطع بتتولد واحد ورا التاني بفاصل 20 ثانية — Gemini المجاني
            // بيسمح بـ 3 طلبات بس في الدقيقة، فـ 3 مقاطع مع بعض كانوا بيخلّصوا الليمت
            // والنص الكبير يفشل. أبطأ، بس النص الطويل بقى يكمّل للآخر.)
            onStatus("بنولّد الصوت… ${chunks.size} أجزاء")
            onProgress?.invoke("audio", startIndex, chunks.size)
            val completed = AtomicInteger(startIndex)
            runParallelOrdered(remaining, 1) { chunk ->
                // حالة حية مع كل مقطع بيبدأ — عشان الشاشة توري حركة مش رقم ثابت.
                onStatus("بنولّد الصوت… خلص ${completed.get()} من ${chunks.size}")
                val bytes = speakChunkWithChain(
                    chunk, voiceName, languageCode, style,
                    apiKey, azureApiKey, azureRegion, elevenLabsApiKey, cartesiaApiKey, gender,
                    liveOrder.get(), onStatus, onProvider, liveOnProviderSuccess,
                    // (Build 56: المفتاح التاني لكل مزود.)
                    apiKey2 = apiKey2,
                    elevenLabsApiKey2 = elevenLabsApiKey2,
                    cartesiaApiKey2 = cartesiaApiKey2,
                    // (Build 59: صوت VoiceTuT المختار.)
                    voiceTutSpeaker = voiceTutSpeaker
                )
                onProgress?.invoke("audio", completed.incrementAndGet(), chunks.size)
                // (Build 52: الاستكمال — احفظ كل مقطع أول بأول، عشان لو وقفنا
                // في النص يبقى اللي اتولد محفوظ.)
                pcmAcc.write(bytes)
                if (completed.get() < chunks.size) {
                    appendSpeechPartial(
                        SpeechPartial(
                            effectiveText, completed.get(), chunks.size,
                            voiceName, languageCode, style, gender
                        ),
                        bytes
                    )
                    delay(20_000)
                }
                bytes
            }
            val wav = File(context.cacheDir, "voice_${System.currentTimeMillis()}.wav")
            wav.writeBytes(AudioUtils.pcmToWav(pcmAcc.toByteArray(), 24000))
            clearSpeechPartial()
            Result.success(wav)
        } catch (e: CreditExhaustedException) {
            Result.failure(IllegalStateException(e.message ?: "رصيد الخدمة خلص."))
        } catch (e: RateLimitException) {
            val msg = if (e is ServiceOverloadedException) {
                "Gemini مشغول دلوقتي من كتر الطلب — استنى شوية وجرّب تاني."
            } else {
                "وصلت للحد المجاني — استنى شوية وجرّب تاني."
            }
            Result.failure(IllegalStateException(msg))
        } catch (e: Exception) {
            // الإلغاء مش خطأ — لازم يعدّي زي ما هو عشان السيرفس يوقف من غير رسالة خطأ.
            if (e is CancellationException) throw e
            Result.failure(
                IllegalStateException("حصلت مشكلة أثناء توليد الصوت: ${e.message ?: "خطأ غير معروف"}")
            )
        }
    }

    /** توليد صوت لجزء واحد بسلسلة المزودين بالترتيب: المختار أولاً، وبعده الباقي. */
    private suspend fun speakChunkWithChain(
        chunk: String,
        voiceName: String,
        languageCode: String,
        style: String,
        apiKey: String,
        azureApiKey: String,
        azureRegion: String,
        elevenLabsApiKey: String,
        cartesiaApiKey: String,
        gender: String,
        order: List<String>,
        onStatus: (String) -> Unit,
        onProvider: ((String) -> Unit)? = null,
        onProviderSuccess: ((String) -> Unit)? = null,
        // (Build 56: المفتاح التاني لكل مزود.)
        apiKey2: String = "",
        elevenLabsApiKey2: String = "",
        cartesiaApiKey2: String = "",
        // (Build 59: صوت VoiceTuT المختار.)
        voiceTutSpeaker: String = ""
    ): ByteArray {
        var lastFailure: Exception? = null
        var fromName = ""
        for (provider in order) {
            try {
                if (lastFailure != null) {
                    onStatus(fallbackStatus(lastFailure, fromName, providerDisplayName(provider)))
                }
                onProvider?.invoke(provider)
                val bytes = when (provider) {
                    "gemini" -> {
                        // (Build 53: 4 موديلات Gemini ورا بعض — كل واحد ليه ليمت يومي مستقل.
                        // 429 من موديل بيروح للي بعده فورًا من غير انتظار؛ لو كلهم ردّوا 429
                        // وكان الليمت ليمت دقيقة، بنستنى 65 ثانية ونجرّب أول موديل مرة واحدة.)
                        // (Build 56: وبعد موديلات المفتاح الأول، موديلات المفتاح التاني.)
                        tryGeminiModels(onStatus, keysFor(apiKey, apiKey2)) { model, key ->
                            speakChunk(chunk, voiceName, languageCode, style, key, model)
                        }
                    }
                    // (Build 53: Edge TTS — صوت سلمى/شاكر من غير مفتاح، بعد موديلات Gemini.)
                    "edge" -> edgeTts.speakChunk(chunk, gender)
                    // (Build 58: VoiceTuT — صوت مصري من صفحة التجربة، يدوي بس.)
                    // (Build 59: بالصوت المختار من الـ 19، أو افتراضي النوع لو مفيش اختيار.)
                    "voicetut" -> voiceTutTts.speakChunk(chunk, gender, voiceTutSpeaker).also { usage.recordVoiceTutRequest() }
                    // (Build 60: الصوت من غير نت — Piper على الموبايل، فصحى بلكنة أردنية.)
                    "offline" -> offlinePack.speak(chunk)
                    "azure" -> {
                        val azureVoice = if (gender == "male") AZURE_EG_MALE_VOICE else AZURE_EG_FEMALE_VOICE
                        speakChunkWithAzure(chunk, azureVoice, azureApiKey, azureRegion, style)
                    }
                    "elevenlabs" -> {
                        val voiceId = if (gender == "male") ELEVENLABS_MALE_VOICE else ELEVENLABS_FEMALE_VOICE
                        speakChunkWithElevenLabs(chunk, voiceId, elevenLabsApiKey, style, elevenLabsApiKey2)
                    }
                    "cartesia" -> speakChunkWithCartesia(chunk, cartesiaApiKey, gender, cartesiaApiKey2)
                    "system" -> speakChunkWithSystem(chunk, languageCode)
                    else -> continue
                }
                onProviderSuccess?.invoke(provider)
                return bytes
            } catch (e: Exception) {
                if (!isFallbackFailure(e)) throw e
                lastFailure = e
                fromName = providerDisplayName(provider)
            }
        }
        throw lastFailure ?: IllegalStateException("مفيش مزود صوت متاح.")
    }

    // ---------------- وضع البودكاست (حوار بين صوتين) ----------------

    private suspend fun generatePodcast(
        text: String,
        languageCode: String,
        apiKey: String,
        onStatus: (String) -> Unit,
        azureApiKey: String = "",
        azureRegion: String = "westeurope",
        elevenLabsApiKey: String = "",
        cartesiaApiKey: String = "",
        voiceOrder: List<String>,
        onProvider: ((String) -> Unit)? = null,
        onProgress: ((phase: String, current: Int, total: Int) -> Unit)? = null,
        // (Build 52: الاستكمال — اسم الصوت والجنس للحالة المحفوظة، وحالة تكملة سابقة.)
        voiceName: String = "",
        gender: String = "female",
        resumeState: SpeechPartial? = null,
        // (Build 53: حجم مقطع الصوت — من الإعدادات.)
        ttsChunkChars: Int = MAX_TTS_CHARS,
        // (Build 56: المفتاح التاني + بدائل كتابة الحوار.)
        apiKey2: String = "",
        elevenLabsApiKey2: String = "",
        cartesiaApiKey2: String = "",
        groqApiKey: String = "",
        groqApiKey2: String = "",
        openRouterApiKey: String = "",
        // (Build 59 fix: صوت VoiceTuT المختار — كان ناقص هنا فالبناء وقع.)
        voiceTutSpeaker: String = ""
    ): Result<File> {
        return try {
            onStatus("بنحوّل النص لحوار بودكاست…")
            onProgress?.invoke("script", 0, 0)
            // (Build 52: الاستكمال — في التكملة نستخدم نفس الحوار المحفوظ،
            // مش نولّد حوار جديد (كان هيطلع مختلف والمقاطع متطابقش).)
            val savedScript = resumeState?.podcastScript
            val script = if (!savedScript.isNullOrBlank()) {
                savedScript
            } else {
                // (Build 56: كتابة الحوار — Gemini الأول، ولو فشل Groq، ولو فشل OpenRouter،
                // بدل الانتظار 65 ثانية وإعادة المحاولة على Gemini زي قبل كده.)
                generatePodcastScriptWithFallbacks(
                    text, languageCode, apiKey, apiKey2,
                    groqApiKey, groqApiKey2, openRouterApiKey, onStatus
                )
            }
            // (Build 66: لو الصوت المختار "من غير نت" والنت موجود، شكّل الحوار
            // بـ Gemini مرة واحدة قبل التقطيع (متخزّن) عشان espeak-ng ينطق صح.
            // أي فشل بيرجع الحوار الأصلي — التشكيل تحسين بس.)
            val diacritizedScript = if (voiceOrder.firstOrNull() == "offline" && isOnline()) {
                diacritizeForOfflineTts(script, keysFor(apiKey, apiKey2).firstOrNull().orEmpty())
            } else {
                script
            }
            // أمان: لو التشكيل بوّظ بادئات "Speaker1:"/"Speaker2:"، نرجع للأصلي
            // (من غيرها تقسيم الحوار بيرجع فاضي والتوليد بيفشل).
            val speakerLines = { s: String ->
                s.lines().count {
                    val t = it.trim()
                    t.startsWith("Speaker1:") || t.startsWith("Speaker2:")
                }
            }
            val speakScript =
                if (diacritizedScript != script && speakerLines(diacritizedScript) < speakerLines(script)) script
                else diacritizedScript
            val chunks = splitPodcastScript(speakScript, ttsChunkChars)
            if (chunks.isEmpty()) {
                throw IllegalStateException("مقدرناش نحوّل النص لحوار — جرّب نص أقصر أو أوضح.")
            }
            // (Build 52: الاستكمال — نفس منطق التوليد العادي.)
            var startIndex = if (resumeState != null && resumeState.total == chunks.size &&
                resumeState.completed in 1 until chunks.size
            ) resumeState.completed else 0
            if (startIndex > 0 && loadSpeechPartialPcm() == null) {
                clearSpeechPartial()
                startIndex = 0
            }
            val remaining = if (startIndex > 0) chunks.subList(startIndex, chunks.size) else chunks
            val pcmAcc = ByteArrayOutputStream()
            if (startIndex > 0) loadSpeechPartialPcm()?.let { pcmAcc.write(it) }
            // (Build 52: مقاطع البودكاست بتتولد واحد ورا التاني بفاصل 20 ثانية — نفس سبب التوليد العادي:
            // Gemini المجاني بيسمح بـ 3 طلبات بس في الدقيقة.)
            onStatus("بنولّد صوت البودكاست… ${chunks.size} أجزاء")
            onProgress?.invoke("audio", startIndex, chunks.size)
            val completed = AtomicInteger(startIndex)
            runParallelOrdered(remaining, 1) { chunk ->
                // حالة حية مع كل مقطع بيبدأ — عشان الشاشة توري حركة مش رقم ثابت.
                onStatus("بنولّد صوت البودكاست… خلص ${completed.get()} من ${chunks.size}")
                val bytes = speakPodcastChunkWithChain(
                    chunk, languageCode, apiKey,
                    azureApiKey, azureRegion, elevenLabsApiKey, cartesiaApiKey,
                    voiceOrder, onStatus, onProvider,
                    // (Build 56: المفتاح التاني لكل مزود.)
                    apiKey2 = apiKey2,
                    elevenLabsApiKey2 = elevenLabsApiKey2,
                    cartesiaApiKey2 = cartesiaApiKey2,
                    // (Build 59: صوت VoiceTuT المختار.)
                    voiceTutSpeaker = voiceTutSpeaker
                )
                onProgress?.invoke("audio", completed.incrementAndGet(), chunks.size)
                pcmAcc.write(bytes)
                if (completed.get() < chunks.size) {
                    appendSpeechPartial(
                        SpeechPartial(
                            text, completed.get(), chunks.size,
                            voiceName, languageCode, "podcast", gender, podcastScript = script
                        ),
                        bytes
                    )
                    delay(20_000)
                }
                bytes
            }
            val wav = File(context.cacheDir, "podcast_${System.currentTimeMillis()}.wav")
            wav.writeBytes(AudioUtils.pcmToWav(pcmAcc.toByteArray(), 24000))
            clearSpeechPartial()
            Result.success(wav)
        } catch (e: CreditExhaustedException) {
            Result.failure(IllegalStateException(e.message ?: "رصيد الخدمة خلص."))
        } catch (e: RateLimitException) {
            val msg = if (e is ServiceOverloadedException) {
                "Gemini مشغول دلوقتي من كتر الطلب — استنى شوية وجرّب تاني."
            } else {
                "وصلت للحد المجاني — استنى شوية وجرّب تاني."
            }
            Result.failure(IllegalStateException(msg))
        } catch (e: Exception) {
            // الإلغاء مش خطأ — لازم يعدّي زي ما هو عشان السيرفس يوقف من غير رسالة خطأ.
            if (e is CancellationException) throw e
            Result.failure(
                IllegalStateException("حصلت مشكلة أثناء توليد البودكاست: ${e.message ?: "خطأ غير معروف"}")
            )
        }
    }

    /** توليد صوت بودكاست لجزء واحد بسلسلة المزودين بالترتيب: المختار أولاً، وبعده الباقي. */
    private suspend fun speakPodcastChunkWithChain(
        chunk: String,
        languageCode: String,
        apiKey: String,
        azureApiKey: String,
        azureRegion: String,
        elevenLabsApiKey: String,
        cartesiaApiKey: String,
        order: List<String>,
        onStatus: (String) -> Unit,
        onProvider: ((String) -> Unit)? = null,
        // (Build 56: المفتاح التاني لكل مزود.)
        apiKey2: String = "",
        elevenLabsApiKey2: String = "",
        cartesiaApiKey2: String = "",
        // (Build 59: صوت VoiceTuT المختار.)
        voiceTutSpeaker: String = ""
    ): ByteArray {
        var lastFailure: Exception? = null
        var fromName = ""
        for (provider in order) {
            try {
                if (lastFailure != null) {
                    onStatus(fallbackStatus(lastFailure, fromName, providerDisplayName(provider)))
                }
                onProvider?.invoke(provider)
                return when (provider) {
                    "gemini" -> {
                        // (Build 53: نفس الـ 4 موديلات زي الصوت العادي — شوف التعليق هناك.)
                        // (Build 56: وبعد موديلات المفتاح الأول، موديلات المفتاح التاني.)
                        tryGeminiModels(onStatus, keysFor(apiKey, apiKey2)) { model, key ->
                            speakPodcastChunk(chunk, languageCode, key, model)
                        }
                    }
                    // (Build 53: Edge TTS للبودكاست — كل سطر بصوت Edge المناسب لدوره
                    // (المقدّم سلمى، الضيف شاكر)، زي Azure بالظبط.)
                    "edge" -> speakPodcastChunkWithEdge(chunk)
                    // (Build 58: VoiceTuT للبودكاست — كل سطر بصوت VoiceTuT المناسب لدوره
                    // (المقدّم ياسمين، الضيف محمد).)
                    // (Build 59: المقدّم هو الصوت المختار (أو ياسمين لو مفيش اختيار)،
                    // والضيف افتراضي النوع المعاكس للمقدّم.)
                    "voicetut" -> speakPodcastChunkWithVoiceTut(chunk, voiceTutSpeaker)
                    // (Build 65: الصوت من غير نت للبودكاست — نفس صوت Piper للمقدّم والضيف.)
                    "offline" -> offlinePack.speak(chunk)
                    "azure" -> speakPodcastChunkWithAzure(chunk, azureApiKey, azureRegion)
                    "elevenlabs" -> speakPodcastChunkWithElevenLabs(chunk, elevenLabsApiKey, elevenLabsApiKey2)
                    "cartesia" -> speakPodcastChunkWithCartesia(chunk, cartesiaApiKey, cartesiaApiKey2)
                    "system" -> speakChunkWithSystem(chunk, languageCode)
                    else -> continue
                }
            } catch (e: Exception) {
                if (!isFallbackFailure(e)) throw e
                lastFailure = e
                fromName = providerDisplayName(provider)
            }
        }
        throw lastFailure ?: IllegalStateException("مفيش مزود صوت متاح.")
    }

    /** تعليمات كتابة حوار البودكاست — بتتبعت كـ system prompt لخدمة الشات
     *  (Groq/OpenRouter)، وبتتضمّن في طلب Gemini مع النص. (Build 56) */
    private fun podcastScriptSystemPrompt(languageCode: String): String {
        val dialect = if (languageCode == "ar-EG") "باللهجة المصرية" else "باللغة العربية الفصحى"
        return "حوّل النص التالي إلى حوار بودكاست طبيعي $dialect بين مقدّم وضيف خبير.\n" +
            "قواعد:\n" +
            "- كل سطر يبدأ بـ \"Speaker1:\" للمقدّم أو \"Speaker2:\" للضيف، ولا تكتب أي سطر آخر.\n" +
            "- المقدّم يسأل أسئلة قصيرة، والضيف يشرح ببساطة ووضوح.\n" +
            "- غطِّ أهم المعلومات اللي في النص، من غير ما تضيف معلومات من برّه النص.\n" +
            "- الحوار مختصر، لا يزيد عن 2000 كلمة."
    }

    /** كتابة حوار البودكاست — Gemini الأول (المفتاح الأول وبعدين التاني)،
     *  ولو فشل Groq (شات لاما — نفس مفتاح التفريغ)، ولو فشل OpenRouter
     *  (موديل مجاني — لو محفوظ مفتاحه). لو التلاتة فشلوا، بنرمي خطأ Gemini
     *  الأصلي عشان الرسالة اللي بتظهر للمستخدم متتغيرش. (Build 56) */
    private suspend fun generatePodcastScriptWithFallbacks(
        text: String,
        languageCode: String,
        apiKey: String,
        apiKey2: String,
        groqApiKey: String,
        groqApiKey2: String,
        openRouterApiKey: String,
        onStatus: (String) -> Unit
    ): String {
        val systemPrompt = podcastScriptSystemPrompt(languageCode)
        var geminiFailure: Exception? = null
        // 1) Gemini — المفتاح الأول وبعدين التاني.
        try {
            return tryKeys(keysFor(apiKey, apiKey2)) { key ->
                generatePodcastScript(text, languageCode, key)
            }
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            geminiFailure = e
        }
        // 2) Groq — شات لاما بنفس مفتاح التفريغ (مش محتاج تسجيل جديد).
        if (groqApiKey.isNotBlank() || groqApiKey2.isNotBlank()) {
            onStatus("Gemini مقدرش يكتب الحوار — بنجرّب Groq…")
            try {
                return tryKeys(keysFor(groqApiKey, groqApiKey2)) { key ->
                    chatComplete(GROQ_CHAT_URL, GROQ_CHAT_MODEL, key, systemPrompt, text)
                }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                // نكمّل لـ OpenRouter.
            }
        }
        // 3) OpenRouter — موديل مجاني (لو فيه مفتاح محفوظ).
        if (openRouterApiKey.isNotBlank()) {
            onStatus("Groq مقدرش يكتب الحوار — بنجرّب OpenRouter…")
            try {
                val script = chatComplete(
                    OPENROUTER_CHAT_URL, OPENROUTER_CHAT_MODEL,
                    openRouterApiKey.trim(), systemPrompt, text
                )
                usage.recordOpenRouterScriptRequest()
                return script
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                // مفيش بديل تاني — نرمي خطأ Gemini الأصلي.
            }
        }
        throw geminiFailure ?: IllegalStateException("مقدرناش نحوّل النص لحوار")
    }

    /** طلب شات واحد لمزوّد شات (Groq أو OpenRouter) — نفس الرسائل والنمط
     *  (OpenAI-compatible): system = تعليمات الحوار، user = النص الأصلي.
     *  404/410 على الموديل (قائمة الموديلات المجانية بتتغير) فشل عادي مش انهيار. (Build 56) */
    private suspend fun chatComplete(
        url: String,
        model: String,
        key: String,
        systemPrompt: String,
        userText: String
    ): String {
        val json = gson.toJson(
            mapOf(
                "model" to model,
                "messages" to listOf(
                    mapOf("role" to "system", "content" to systemPrompt),
                    mapOf("role" to "user", "content" to userText)
                ),
                "temperature" to 0.3
            )
        )
        val request = Request.Builder()
            .url(url)
            .addHeader("Authorization", "Bearer $key")
            .post(json.toRequestBody("application/json".toMediaType()))
            .build()
        return withTimeout(90_000) {
            withContext(Dispatchers.IO) {
                http.newCall(request).executeCancellable().use { resp ->
                    if (resp.code == 429) throw RateLimitException()
                    if (resp.code == 503) throw ServiceOverloadedException()
                    // (Build 56: 410 يعني الموديل اتشال من القائمة المجانية — فشل عادي مش انهيار.)
                    if (resp.code == 410) throw ProviderFailureException("الموديل اتشال من القائمة المجانية")
                    if (!resp.isSuccessful) {
                        throwServiceError("خطأ من خدمة الشات", resp.code, okHttpErrorDetail(resp))
                    }
                    val bodyString = resp.body?.string().orEmpty()
                    val content = JSONObject(bodyString)
                        .optJSONArray("choices")?.optJSONObject(0)
                        ?.optJSONObject("message")?.optString("content").orEmpty().trim()
                    if (content.isBlank()) throw IllegalStateException("خدمة الشات رجّعت رد فاضي")
                    content
                }
            }
        }
    }

    /**
     * تشكيل نص للصوت من غير نت (Build 66) — Gemini بيشكّل النص مرة واحدة
     * (متخزّن في cacheDir بمفتاح hash النص، فالنص نفسه مبيتشكّلش مرتين)،
     * عشان espeak-ng ينطق الحروف صح بدل ما يخمّن التشكيل.
     * بيرجع النص الأصلي في كل حالات الفشل (مفيش مفتاح، نص أطول من 20000
     * حرف، مهلة، رد فاضي، أو رد أقصر من نص النص الأصلي) — التشكيل تحسين
     * بس، مش خطوة ممكن توقّف التوليد. الإلغاء من المستخدم بيعدّي زي ما هو.
     */
    private suspend fun diacritizeForOfflineTts(text: String, apiKey: String): String {
        if (apiKey.isBlank() || text.length > 20000) return text
        val hash = try {
            MessageDigest.getInstance("SHA-256")
                .digest(text.toByteArray(Charsets.UTF_8))
                .joinToString("") { "%02x".format(it) }
        } catch (ignored: Exception) {
            return text
        }
        val cacheFile = File(context.cacheDir, "diacritize_$hash.txt")
        try {
            if (cacheFile.isFile) {
                val cached = cacheFile.readText().trim()
                if (cached.isNotBlank()) return cached
            }
        } catch (ignored: Exception) {
        }
        val diacritized = try {
            withTimeoutOrNull(45_000) {
                val prompt =
                    "شكِّل النص العربي التالي تشكيلًا كاملًا صحيحًا باللغة العربية الفصحى، " +
                        "مع الحفاظ على كل كلمة ومعناها وترتيبها وعلامات الترقيم. " +
                        "أعد النص نفسه مشكولًا فقط، دون أي شرح أو إضافة أو حذف:\n\n$text"
                val body = GenerateRequest(
                    contents = listOf(Content(parts = listOf(Part(text = prompt))))
                )
                val resp = withContext(Dispatchers.IO) {
                    api.generateContent(TEXT_MODEL, apiKey, body)
                }
                if (!resp.isSuccessful) return@withTimeoutOrNull null
                resp.body()?.candidates?.firstOrNull()?.content?.parts
                    ?.mapNotNull { it.text }
                    ?.joinToString("")?.trim()
            }
        } catch (e: CancellationException) {
            throw e
        } catch (ignored: Exception) {
            null
        } ?: return text
        if (diacritized.isBlank() || diacritized.length < text.length / 2) return text
        try {
            cacheFile.writeText(diacritized)
        } catch (ignored: Exception) {
        }
        return diacritized
    }

    private suspend fun generatePodcastScript(text: String, languageCode: String, apiKey: String): String {
        val prompt = podcastScriptSystemPrompt(languageCode) + "\n\nالنص:\n$text"
        val body = GenerateRequest(
            contents = listOf(Content(parts = listOf(Part(text = prompt))))
        )
        val resp = withContext(Dispatchers.IO) {
            api.generateContent(TEXT_MODEL, apiKey, body)
        }
        if (resp.code() == 429) throw RateLimitException()
        if (resp.code() == 503) throw ServiceOverloadedException()
        if (!resp.isSuccessful) {
            throwServiceError("خطأ من الخدمة", resp.code(), serviceErrorDetail(resp))
        }
        return resp.body()?.candidates?.firstOrNull()?.content?.parts
            ?.mapNotNull { it.text }
            ?.joinToString("") ?: ""
    }

    private fun splitPodcastScript(script: String, maxChars: Int = MAX_TTS_CHARS): List<String> {
        val lines = script.lines()
            .map { it.trim() }
            .filter { it.startsWith("Speaker1:") || it.startsWith("Speaker2:") }
        val chunks = mutableListOf<String>()
        val cur = StringBuilder()
        for (line in lines) {
            if (cur.length + line.length + 1 > maxChars && cur.isNotEmpty()) {
                chunks.add(cur.toString().trim())
                cur.clear()
            }
            if (cur.isNotEmpty()) cur.append("\n")
            cur.append(line)
        }
        if (cur.isNotEmpty()) chunks.add(cur.toString().trim())
        return chunks
    }

    /** يقرأ جسم خطأ 429 من Gemini ويحدد نوع الليمت من الـ quotaId:
     *  "GenerateRequestsPerDayPerProject" يعني ليمت النهارده (مفيش فايدة من الانتظار)،
     *  و"GenerateRequestsPerMinutePerProject" يعني ليمت الدقيقة (الانتظار 65 ثانية غالبًا بيكفي).
     *  لو الجسم مش مقروء، بنعتبره ليمت دقيقة (سلوك Build 51 القديم). */
    private fun geminiQuotaException(errorBody: String): RateLimitException {
        return if (errorBody.contains("PerDay")) GeminiQuotaException(perDay = true)
        else if (errorBody.contains("PerMinute")) GeminiQuotaException(perDay = false)
        else RateLimitException()
    }

    /** يجرّب موديلات Gemini للنطق واحد ورا التاني (كل موديل ليه ليمت يومي مستقل):
     *  429 من موديل → الموديل اللي بعده فورًا من غير انتظار. لو كل الموديلات ردّت 429
     *  وكان الليمت ليمت دقيقة (مش ليمت يوم)، نستنى 65 ثانية ونجرّب أول موديل مرة واحدة.
     *  404 من موديل (اتقفل — زي 2.5 و3.1 بعد 18 ديسمبر 2026) بيتخطّى للموديل اللي بعده.
     *  (Build 56: بعد موديلات المفتاح الأول، موديلات المفتاح التاني بنفس الترتيب؛
     *  والاستهلاك بيتعدّ على المفتاح اللي نجح فعلاً.) */
    private suspend fun tryGeminiModels(
        onStatus: (String) -> Unit,
        keys: List<String>,
        generate: suspend (String, String) -> ByteArray
    ): ByteArray {
        var lastFailure: Exception? = null
        var sawPerMinute429 = false
        for ((keyIndex, key) in keys.withIndex()) {
            for (model in GEMINI_TTS_MODELS) {
                try {
                    // (Build 54: الاستهلاك — عدّ الموديل اللي نجح فعلاً، مش اللي جرّبناه وفشل.)
                    val bytes = generate(model, key)
                    usage.recordGeminiTts(model, keyIndex + 1)
                    return bytes
                } catch (e: GeminiQuotaException) {
                    if (!e.perDay) sawPerMinute429 = true
                    lastFailure = e
                } catch (e: RateLimitException) {
                    sawPerMinute429 = true
                    lastFailure = e
                } catch (e: ProviderFailureException) {
                    lastFailure = e
                }
            }
        }
        if (sawPerMinute429) {
            onStatus("الليمت في الدقيقة خلص — بنستنى شوية…")
            delay(65_000)
            // (Build 54: الاستهلاك — إعادة المحاولة دي طلب حقيقي تاني على نفس الموديل.)
            val bytes = generate(TTS_MODEL, keys.first())
            usage.recordGeminiTts(TTS_MODEL, 1)
            return bytes
        }
        throw lastFailure ?: ProviderFailureException("Gemini مش شغال")
    }

    private suspend fun speakPodcastChunk(
        chunk: String,
        languageCode: String,
        apiKey: String,
        model: String = TTS_MODEL
    ): ByteArray {
        val fullText = "اقرأ الحوار التالي بصوتين: Speaker1 مقدّم بودكاست متحمس، وSpeaker2 ضيف خبير هادئ:\n" + chunk
        val body = GenerateRequest(
            contents = listOf(Content(parts = listOf(Part(text = fullText)))),
            generationConfig = GenerationConfig(
                responseModalities = listOf("AUDIO"),
                speechConfig = SpeechConfig(
                    languageCode = languageCode,
                    multiSpeakerVoiceConfig = MultiSpeakerVoiceConfig(
                        listOf(
                            SpeakerVoiceConfig("Speaker1", VoiceConfig(PrebuiltVoiceConfig(PODCAST_HOST_VOICE))),
                            SpeakerVoiceConfig("Speaker2", VoiceConfig(PrebuiltVoiceConfig(PODCAST_GUEST_VOICE)))
                        )
                    )
                )
            )
        )
        val resp = withContext(Dispatchers.IO) {
            api.generateContent(model, apiKey, body)
        }
        if (resp.code() == 429) {
            val body = try { resp.errorBody()?.string().orEmpty() } catch (e: Exception) { "" }
            throw geminiQuotaException(body)
        }
        if (resp.code() == 503) throw ServiceOverloadedException()
        if (!resp.isSuccessful) {
            throwServiceError("خطأ من خدمة الصوت", resp.code(), serviceErrorDetail(resp))
        }
        val data = resp.body()?.candidates?.firstOrNull()?.content?.parts
            ?.firstOrNull { it.inlineData != null }?.inlineData?.data
            ?: throw IllegalStateException("الخدمة رجّعت صوت فاضي")
        return Base64.decode(data, Base64.DEFAULT)
    }

    // ---------------- المفاتيح الاحتياطية (التفريغ: Groq ثم Deepgram — الصوت: Azure ثم ElevenLabs ثم Cartesia) ----------------

    /** اسم ملف آمن لرفع Groq — Whisper بيرفض الأسماء من غير امتداد صوتي معروف (زي mp4.339206). */
    private fun safeAudioFileName(mimeType: String): String = when (mimeType) {
        "audio/mpeg" -> "audio.mp3"
        "audio/wav" -> "audio.wav"
        "audio/ogg" -> "audio.ogg"
        "audio/flac" -> "audio.flac"
        "audio/aac" -> "audio.aac"
        "video/mp4" -> "audio.mp4"
        else -> "audio.m4a"
    }

    private suspend fun transcribeWithGroq(file: File, mimeType: String, groqKey: String): String {
        if (file.length() > GROQ_MAX_FILE_BYTES) {
            throw ProviderFailureException("الجزء أكبر من 25 ميجا — Groq مش بيقبل ملفات أكبر من كده.")
        }
        val body = MultipartBody.Builder()
            .setType(MultipartBody.FORM)
            .addFormDataPart("file", safeAudioFileName(mimeType), file.asRequestBody(mimeType.toMediaType()))
            .addFormDataPart("model", GROQ_STT_MODEL)
            .addFormDataPart("language", "ar")
            .addFormDataPart("response_format", "json")
            .build()
        val request = Request.Builder()
            .url(GROQ_STT_URL)
            .addHeader("Authorization", "Bearer $groqKey")
            .post(body)
            .build()
        return withContext(Dispatchers.IO) {
            http.newCall(request).executeCancellable().use { resp ->
                if (resp.code == 429) throw RateLimitException()
                if (resp.code == 503) throw ServiceOverloadedException()
                if (!resp.isSuccessful) {
                    throwServiceError("خطأ من Groq", resp.code, okHttpErrorDetail(resp))
                }
                val parsed = gson.fromJson(resp.body?.string(), GroqTranscriptionResponse::class.java)
                val text = parsed.text?.trim()?.takeIf { it.isNotEmpty() }
                    ?: throw IllegalStateException("Groq رجّع نص فاضي")
                // (Build 54: الاستهلاك — ثواني الصوت اللي اتبعتت فعلاً لـ Groq
                // (الليمت 8 ساعات/يوم). لو مدة الملف مش معروفة بترجع 0 ومبتتعدّش.)
                usage.recordGroqSeconds(AudioUtils.getDurationMs(file) / 1000)
                text
            }
        }
    }

    private suspend fun transcribeWithDeepgram(file: File, mimeType: String, deepgramKey: String): String {
        val request = Request.Builder()
            .url(DEEPGRAM_STT_URL)
            .addHeader("Authorization", "Token $deepgramKey")
            .post(file.asRequestBody(mimeType.toMediaType()))
            .build()
        return withContext(Dispatchers.IO) {
            http.newCall(request).executeCancellable().use { resp ->
                if (resp.code == 429) throw RateLimitException()
                if (resp.code == 503) throw ServiceOverloadedException()
                if (resp.code == 401 || resp.code == 403) {
                    throw IllegalStateException("مفتاح Deepgram مش شغال — اتأكد من نسخه صح من الإعدادات.")
                }
                if (resp.code == 402) {
                    throw CreditExhaustedException("رصيد Deepgram خلص — الرصيد المجاني ٢٠٠ دولار مرة واحدة.")
                }
                if (!resp.isSuccessful) {
                    throwServiceError("خطأ من Deepgram", resp.code, okHttpErrorDetail(resp))
                }
                val parsed = gson.fromJson(resp.body?.string(), DeepgramTranscriptionResponse::class.java)
                val text = parsed.results?.channels?.firstOrNull()?.alternatives?.firstOrNull()?.transcript?.trim()
                    ?.takeIf { it.isNotEmpty() }
                    ?: throw IllegalStateException("Deepgram رجّع نص فاضي")
                // (Build 54: الاستهلاك — طلب تفريغ ناجح واحد (الرصيد 200 دولار مرة واحدة).)
                usage.recordDeepgramRequest()
                text
            }
        }
    }

    /** فشل يستاهل التبديل للمزوّد اللي بعده: تجاوز حد أو ضغط أو انتهاء رصيد أو رفض المزوّد للطلب (400) أو خطأ داخلي من السيرفر (500).
     *  (Build 53: خطأ الشبكة (IOException) كمان — لما النت يفصل، السلسلة تكمّل مع البديل (صوت النظام بيشتغل من غير نت)
     *  بدل ما التوليد يموت على أول مزوّد. الإلغاء من المستخدم (CancellationException) مش IOException، فبيعدّي زي ما هو.) */
    private fun isFallbackFailure(e: Exception): Boolean =
        e is RateLimitException || e is CreditExhaustedException || e is ProviderFailureException ||
            e is IOException

    /** ترتيب المزودين: المختار يدويًا أولاً، وبعده باقي المزودين المتاحين بالترتيب الافتراضي. */
    private fun orderedProviders(
        preferred: String,
        defaultOrder: List<String>,
        isAvailable: (String) -> Boolean
    ): List<String> {
        val ordered = mutableListOf<String>()
        if (preferred != "auto" && preferred in defaultOrder && isAvailable(preferred)) {
            ordered.add(preferred)
        }
        for (p in defaultOrder) {
            if (p !in ordered && isAvailable(p)) ordered.add(p)
        }
        return ordered
    }

    /** رسالة حالة عند الانتقال من مزوّد لمزوّد بديل. */
    private fun fallbackStatus(cause: Exception, fromName: String, toName: String): String =
        when (cause) {
            is ServiceOverloadedException -> "$fromName مشغول دلوقتي — بنكمّل مع $toName…"
            is GeminiQuotaException -> if (cause.perDay) {
                "ليمت $fromName لليوم خلص — بنكمّل مع $toName…"
            } else {
                "الليمت في الدقيقة خلص — بنكمّل مع $toName…"
            }
            is CreditExhaustedException -> "رصيد $fromName خلص — بنكمّل مع $toName…"
            is IOException -> "مفيش اتصال بالإنترنت — بنكمّل مع $toName…"
            is ProviderFailureException -> when {
                cause.message?.contains("25 ميجا") == true -> "الجزء أكبر من 25 ميجا — بنكمّل مع $toName…"
                else -> "$fromName حصله خطأ — بنكمّل مع $toName…"
            }
            else -> "ليمت $fromName خلص — بنكمّل مع $toName…"
        }

    private suspend fun speakChunkWithAzure(
        chunk: String,
        azureVoice: String,
        azureKey: String,
        azureRegion: String,
        style: String = ""
    ): ByteArray {
        // أسلوب السرد القصصي في Azure: إيقاع أبطأ ونبرة أهدى ووقفات بعد الجمل والفواصل (SSML).
        val inner = if (style == "story") {
            "<prosody rate='slow' pitch='-2%'>" + storyBreaks(escapeXml(chunk)) + "</prosody>"
        } else {
            escapeXml(chunk)
        }
        val ssml = "<speak version='1.0' xml:lang='ar-EG'><voice xml:lang='ar-EG' name='$azureVoice'>$inner</voice></speak>"
        val request = Request.Builder()
            .url("https://$azureRegion.tts.speech.microsoft.com/cognitiveservices/v1")
            .addHeader("Ocp-Apim-Subscription-Key", azureKey)
            .addHeader("Content-Type", "application/ssml+xml")
            .addHeader("X-Microsoft-OutputFormat", "raw-24khz-16bit-mono-pcm")
            .addHeader("User-Agent", "memo-voice-studio")
            .post(ssml.toRequestBody("application/ssml+xml".toMediaType()))
            .build()
        // لو Azure علّق من غير رد، بعد 40 ثانية بنبدّل للبديل بدل ما نستنى 120 ثانية.
        try {
            return withTimeout(40_000) {
                withContext(Dispatchers.IO) {
                    http.newCall(request).executeCancellable().use { resp ->
                        if (resp.code == 429) throw RateLimitException()
                        if (resp.code == 503) throw ServiceOverloadedException()
                        if (!resp.isSuccessful) {
                            throwServiceError("خطأ من Azure", resp.code, okHttpErrorDetail(resp))
                        }
                        resp.body?.bytes() ?: throw IllegalStateException("Azure رجّع صوت فاضي")
                    }
                }
            }
        } catch (e: TimeoutCancellationException) {
            throw ProviderFailureException("Azure مردّش خلال 40 ثانية — بنكمّل مع البديل…")
        }
    }

    private suspend fun speakPodcastChunkWithAzure(
        chunk: String,
        azureKey: String,
        azureRegion: String
    ): ByteArray {
        val out = ByteArrayOutputStream()
        for (line in chunk.lines()) {
            val trimmed = line.trim()
            if (trimmed.isBlank()) continue
            val (voice, spoken) = when {
                trimmed.startsWith("Speaker1:") -> AZURE_EG_FEMALE_VOICE to trimmed.removePrefix("Speaker1:").trim()
                trimmed.startsWith("Speaker2:") -> AZURE_EG_MALE_VOICE to trimmed.removePrefix("Speaker2:").trim()
                else -> continue
            }
            if (spoken.isBlank()) continue
            out.write(speakChunkWithAzure(spoken, voice, azureKey, azureRegion))
        }
        return out.toByteArray()
    }

    /** بودكاست مع Edge TTS — كل سطر بصوت Edge المناسب لدوره (المقدّم سلمى، الضيف شاكر). */
    private suspend fun speakPodcastChunkWithEdge(chunk: String): ByteArray {
        val out = ByteArrayOutputStream()
        for (line in chunk.lines()) {
            val trimmed = line.trim()
            if (trimmed.isBlank()) continue
            val (gender, spoken) = when {
                trimmed.startsWith("Speaker1:") -> "female" to trimmed.removePrefix("Speaker1:").trim()
                trimmed.startsWith("Speaker2:") -> "male" to trimmed.removePrefix("Speaker2:").trim()
                else -> continue
            }
            if (spoken.isBlank()) continue
            out.write(edgeTts.speakChunk(spoken, gender))
        }
        return out.toByteArray()
    }

    /** بودكاست مع VoiceTuT — كل سطر بصوت VoiceTuT المناسب لدوره: المقدّم هو الصوت المختار
     *  (أو ياسمين لو مفيش اختيار)، والضيف افتراضي النوع المعاكس للمقدّم. (Build 59) */
    private suspend fun speakPodcastChunkWithVoiceTut(chunk: String, voiceTutSpeaker: String = ""): ByteArray {
        val host = VoiceTutTts.podcastHostSpeaker(voiceTutSpeaker)
        val guest = VoiceTutTts.podcastGuestSpeaker(host)
        val out = ByteArrayOutputStream()
        for (line in chunk.lines()) {
            val trimmed = line.trim()
            if (trimmed.isBlank()) continue
            val (speaker, spoken) = when {
                trimmed.startsWith("Speaker1:") -> host to trimmed.removePrefix("Speaker1:").trim()
                trimmed.startsWith("Speaker2:") -> guest to trimmed.removePrefix("Speaker2:").trim()
                else -> continue
            }
            if (spoken.isBlank()) continue
            val speakerGender = VoiceTutTts.genderOfSpeaker(speaker) ?: "female"
            out.write(voiceTutTts.speakChunk(spoken, speakerGender, speaker).also { usage.recordVoiceTutRequest() })
        }
        return out.toByteArray()
    }

    /** توليد صوت لمقطع بصوت النظام (Android TextToSpeech) — بديل أخير مجاني وبلا حدود.
     * (Build 52: لما كل المزودات السحابية تفشل/تخلّص، صوت الموبايل نفسه يكمّل النص
     * بدل ما التوليد يقف. الصوت روبوتي أكتر من Gemini ومش باللهجة المصرية،
     * بس بيشتغل من غير نت ومن غير مفتاح ومن غير ليمت.) */
    private suspend fun speakChunkWithSystem(chunk: String, languageCode: String): ByteArray {
        val wavBytes = withTimeoutOrNull(120_000) {
            withContext(Dispatchers.Main) {
                suspendCancellableCoroutine<ByteArray> { cont ->
                    var tts: TextToSpeech? = null
                    var done = false
                    val outFile = File(context.cacheDir, "system-tts-${System.currentTimeMillis()}.wav")
                    fun cleanup() {
                        try { outFile.delete() } catch (ignored: Exception) { }
                        try { tts?.stop() } catch (ignored: Exception) { }
                        try { tts?.shutdown() } catch (ignored: Exception) { }
                    }
                    fun finishOk(bytes: ByteArray) {
                        if (done) return
                        done = true
                        cleanup()
                        if (cont.isActive) cont.resume(bytes)
                    }
                    fun finishErr(e: Exception) {
                        if (done) return
                        done = true
                        cleanup()
                        if (cont.isActive) cont.resumeWithException(e)
                    }
                    cont.invokeOnCancellation { cleanup() }
                    try {
                        tts = TextToSpeech(context) { status ->
                            if (!cont.isActive) {
                                try { tts?.shutdown() } catch (ignored: Exception) { }
                                return@TextToSpeech
                            }
                            if (status != TextToSpeech.SUCCESS) {
                                finishErr(ProviderFailureException("صوت النظام مش شغال على الموبايل ده"))
                                return@TextToSpeech
                            }
                            val engine = tts
                            if (engine == null) {
                                finishErr(ProviderFailureException("صوت النظام مش شغال على الموبايل ده"))
                                return@TextToSpeech
                            }
                            // جرّب العربية المصرية الأول، وبعدين العربية العامة لو مش متاحة.
                            val locales = if (languageCode == "ar-001") {
                                listOf(Locale("ar"), Locale("ar", "EG"))
                            } else {
                                listOf(Locale("ar", "EG"), Locale("ar"))
                            }
                            var langOk = false
                            for (loc in locales) {
                                if (engine.setLanguage(loc) >= TextToSpeech.LANG_AVAILABLE) {
                                    langOk = true
                                    break
                                }
                            }
                            if (!langOk) {
                                finishErr(ProviderFailureException("الصوت العربي مش متثبت في صوت النظام — نزّله من إعدادات الموبايل"))
                                return@TextToSpeech
                            }
                            engine.setOnUtteranceProgressListener(object : UtteranceProgressListener() {
                                override fun onStart(utteranceId: String?) {}
                                override fun onDone(utteranceId: String?) {
                                    try {
                                        val bytes = outFile.readBytes()
                                        if (bytes.isEmpty()) finishErr(ProviderFailureException("صوت النظام رجّع صوت فاضي"))
                                        else finishOk(bytes)
                                    } catch (e: Exception) {
                                        finishErr(ProviderFailureException("مش قادر أقرأ صوت النظام"))
                                    }
                                }
                                override fun onError(utteranceId: String?) {
                                    finishErr(ProviderFailureException("صوت النظام مقدرش ينطق المقطع ده"))
                                }
                                override fun onError(utteranceId: String?, errorCode: Int) {
                                    finishErr(ProviderFailureException("صوت النظام مقدرش ينطق المقطع ده"))
                                }
                            })
                            val rc = engine.synthesizeToFile(chunk, null, outFile, "memo-${System.currentTimeMillis()}")
                            if (rc != TextToSpeech.SUCCESS) {
                                finishErr(ProviderFailureException("صوت النظام مقدرش يبدأ النطق"))
                            }
                        }
                    } catch (e: Exception) {
                        if (e is CancellationException) throw e
                        if (cont.isActive) cont.resumeWithException(
                            ProviderFailureException("صوت النظام مش شغال: ${e.message ?: ""}")
                        )
                    }
                }
            }
        } ?: throw ProviderFailureException("صوت النظام اتأخر — جرّب تاني")
        return systemWavToPcm(wavBytes)
    }

    /** يحوّل ملف WAV اللي بيطلعه صوت النظام لـ PCM 16-bit أحادي 24kHz (نفس صيغة Gemini).
     * بيمسح الـ chunks بالترتيب (مش بيفترض هيدر 44 بايت ثابت) وبيحوّل ستيريو لأحادي
     * وبيعيد العيّنة للتردد المطلوب باستيفاء خطي. */
    fun systemWavToPcm(wavBytes: ByteArray): ByteArray {
        try {
            if (wavBytes.size < 44) throw ProviderFailureException("صوت النظام رجّع ملف مش سليم")
            fun u16le(off: Int): Int = (wavBytes[off].toInt() and 0xFF) or ((wavBytes[off + 1].toInt() and 0xFF) shl 8)
            fun u32le(off: Int): Int = u16le(off) or (u16le(off + 2) shl 16)
            if (String(wavBytes, 0, 4, Charsets.US_ASCII) != "RIFF" ||
                String(wavBytes, 8, 4, Charsets.US_ASCII) != "WAVE"
            ) throw ProviderFailureException("صوت النظام رجّع ملف مش سليم")
            var pos = 12
            var channels = 0
            var sampleRate = 0
            var bits = 0
            var dataOff = -1
            var dataLen = 0
            while (pos + 8 <= wavBytes.size) {
                val id = String(wavBytes, pos, 4, Charsets.US_ASCII)
                val size = u32le(pos + 4)
                val body = pos + 8
                if (body + size > wavBytes.size) break
                when (id) {
                    "fmt " -> {
                        val format = u16le(body)
                        if (format != 1) throw ProviderFailureException("صوت النظام رجّع صيغة مش مدعومة")
                        channels = u16le(body + 2)
                        sampleRate = u32le(body + 4)
                        bits = u16le(body + 14)
                    }
                    "data" -> { dataOff = body; dataLen = size }
                }
                pos = body + size + (size % 2)
            }
            if (dataOff < 0 || channels <= 0 || sampleRate <= 0 || bits != 16) {
                throw ProviderFailureException("صوت النظام رجّع ملف مش سليم")
            }
            // PCM 16-bit -> عينات، ستيريو لأحادي بالمتوسط.
            val frames = dataLen / 2 / channels
            val mono = ShortArray(frames)
            for (i in 0 until frames) {
                var sum = 0
                for (c in 0 until channels) {
                    val off = dataOff + (i * channels + c) * 2
                    val s = (wavBytes[off].toInt() and 0xFF) or (wavBytes[off + 1].toInt() shl 8)
                    sum += s
                }
                mono[i] = (sum / channels).toShort()
            }
            // إعادة عيّنة لـ 24kHz (نفس المنطق متشارك مع Edge TTS في AudioUtils).
            return AudioUtils.resamplePcm16MonoTo24k(mono, sampleRate)
        } catch (e: ProviderFailureException) {
            throw e
        } catch (e: Exception) {
            throw ProviderFailureException("مش قادر أقرأ صوت النظام")
        }
    }

    private suspend fun speakChunkWithElevenLabs(
        chunk: String,
        voiceId: String,
        elevenLabsKey: String,
        style: String = "",
        elevenLabsKey2: String = ""
    ): ByteArray {
        // أسلوب السرد القصصي في ElevenLabs: ثبات أقل = تعبير وتنويع أكتر في النبرة.
        val stability = if (style == "story") 0.3 else 0.5
        val json = gson.toJson(
            mapOf(
                "text" to chunk,
                "model_id" to ELEVENLABS_TTS_MODEL,
                "voice_settings" to mapOf("stability" to stability, "similarity_boost" to 0.75)
            )
        )
        // (Build 56: لو المفتاح الأول خلّص رصيده، نفس المقطع يتجرّب بالمفتاح التاني.)
        return tryKeys(keysFor(elevenLabsKey, elevenLabsKey2)) { key ->
            val request = Request.Builder()
                .url("$ELEVENLABS_TTS_URL/$voiceId?output_format=pcm_24000")
                .addHeader("xi-api-key", key)
                .post(json.toRequestBody("application/json".toMediaType()))
                .build()
            // لو ElevenLabs علّق من غير رد، بعد 40 ثانية بنبدّل للبديل بدل ما نستنى 120 ثانية.
            try {
                withTimeout(40_000) {
                    withContext(Dispatchers.IO) {
                        http.newCall(request).executeCancellable().use { resp ->
                        if (resp.code == 429) throw RateLimitException()
                        if (resp.code == 503) throw ServiceOverloadedException()
                        if (resp.code == 401 || resp.code == 403) {
                            // (Build 47: رد ElevenLabs الحقيقي بيفرّق بين 3 حاجات التطبيق كان بيخلطهم في رسالة واحدة —
                            // "المفتاح مش شغال": المفتاح غلط فعلاً (invalid_api_key)، أو الرصيد خلص (quota_exceeded —
                            // وده بيرجع 401 مش 402)، أو المفتاح ناقصه صلاحية توليد الصوت (insufficient_permissions —
                            // مفاتيح ElevenLabs مقيّدة افتراضيًا). الاختبار في الإعدادات بيشوف المفتاح موجود بس (GET /v1/user)،
                            // فممكن يقول "شغال" والتوليد يفشل — الرسالة هنا بقت بتقول السبب الحقيقي.)
                            val detail = okHttpErrorDetail(resp)
                            if (detail.contains("quota_exceeded")) {
                                throw CreditExhaustedException("رصيد ElevenLabs خلص — بييجي ١٠ آلاف نقطة جديدة كل شهر.")
                            }
                            if (detail.contains("insufficient_permissions")) {
                                throw IllegalStateException("مفتاح ElevenLabs ناقصه صلاحية توليد الصوت — فعّلها من elevenlabs.io ← Developers ← API Keys.")
                            }
                            throw IllegalStateException("مفتاح ElevenLabs مش شغال — اتأكد من نسخه صح من الإعدادات. (رد ElevenLabs: $detail)")
                        }
                        if (resp.code == 402) {
                            throw CreditExhaustedException("رصيد ElevenLabs المجاني خلص — بييجي ١٠ آلاف نقطة جديدة كل شهر.")
                        }
                        if (!resp.isSuccessful) {
                            throwServiceError("خطأ من ElevenLabs", resp.code, okHttpErrorDetail(resp))
                        }
                        val bytes = resp.body?.bytes() ?: throw IllegalStateException("ElevenLabs رجّع صوت فاضي")
                        if (bytes.isEmpty()) throw IllegalStateException("ElevenLabs رجّع صوت فاضي")
                        bytes
                        }
                    }
                }
            } catch (e: TimeoutCancellationException) {
                throw ProviderFailureException("ElevenLabs مردّش خلال 40 ثانية — بنكمّل مع البديل…")
            }
        }
    }

    private suspend fun speakPodcastChunkWithElevenLabs(chunk: String, elevenLabsKey: String, elevenLabsKey2: String = ""): ByteArray {
        val out = ByteArrayOutputStream()
        for (line in chunk.lines()) {
            val trimmed = line.trim()
            if (trimmed.isBlank()) continue
            val (voiceId, spoken) = when {
                trimmed.startsWith("Speaker1:") -> ELEVENLABS_MALE_VOICE to trimmed.removePrefix("Speaker1:").trim()
                trimmed.startsWith("Speaker2:") -> ELEVENLABS_FEMALE_VOICE to trimmed.removePrefix("Speaker2:").trim()
                else -> continue
            }
            if (spoken.isBlank()) continue
            out.write(speakChunkWithElevenLabs(spoken, voiceId, elevenLabsKey, "", elevenLabsKey2))
        }
        return out.toByteArray()
    }

    private suspend fun speakChunkWithCartesia(chunk: String, cartesiaKey: String, gender: String = "female", cartesiaKey2: String = ""): ByteArray {
        val json = gson.toJson(
            mapOf(
                "model_id" to CARTESIA_TTS_MODEL,
                "transcript" to chunk,
                "voice" to (if (gender == "male") CARTESIA_MALE_VOICE else CARTESIA_FEMALE_VOICE),
                "output_format" to mapOf(
                    "container" to "raw",
                    "encoding" to "pcm_s16le",
                    "sample_rate" to 24000
                ),
                "language" to "ar"
            )
        )
        // (Build 56: لو المفتاح الأول خلّص رصيده، نفس المقطع يتجرّب بالمفتاح التاني.)
        return tryKeys(keysFor(cartesiaKey, cartesiaKey2)) { key ->
            val request = Request.Builder()
                .url(CARTESIA_TTS_URL)
                .addHeader("X-API-Key", key)
                .addHeader("Cartesia-Version", "2024-06-10")
                .post(json.toRequestBody("application/json".toMediaType()))
                .build()
            // لو Cartesia علّق من غير رد، بعد 40 ثانية بنبدّل للبديل بدل ما نستنى 120 ثانية.
            try {
                withTimeout(40_000) {
                    withContext(Dispatchers.IO) {
                        http.newCall(request).executeCancellable().use { resp ->
                            if (resp.code == 429) throw RateLimitException()
                            if (resp.code == 503) throw ServiceOverloadedException()
                            if (resp.code == 401 || resp.code == 403) {
                                throw IllegalStateException("مفتاح Cartesia مش شغال — اتأكد من نسخه صح من الإعدادات.")
                            }
                            if (resp.code == 402) {
                                throw CreditExhaustedException("رصيد Cartesia المجاني خلص — بييجي ٢٠ ألف نقطة جديدة كل شهر.")
                            }
                            if (!resp.isSuccessful) {
                                throwServiceError("خطأ من Cartesia", resp.code, okHttpErrorDetail(resp))
                            }
                            val bytes = resp.body?.bytes() ?: throw IllegalStateException("Cartesia رجّع صوت فاضي")
                            if (bytes.isEmpty()) throw IllegalStateException("Cartesia رجّع صوت فاضي")
                            // (Build 54: الاستهلاك — الحروف اللي اتبعتت فعلاً لـ Cartesia
                            // (الليمت 20 ألف حرف/شهر). البودكاست بينده الدالة دي لكل سطر لوحده،
                            // فكل سطر بيتعدّ بحروفه بالظبط.)
                            usage.recordCartesiaChars(chunk.length)
                            bytes
                        }
                    }
                }
            } catch (e: TimeoutCancellationException) {
                throw ProviderFailureException("Cartesia مردّش خلال 40 ثانية — بنكمّل مع البديل…")
            }
        }
    }

    private suspend fun speakPodcastChunkWithCartesia(chunk: String, cartesiaKey: String, cartesiaKey2: String = ""): ByteArray {
        val out = ByteArrayOutputStream()
        for (line in chunk.lines()) {
            val trimmed = line.trim()
            if (trimmed.isBlank()) continue
            val spoken = when {
                trimmed.startsWith("Speaker1:") -> trimmed.removePrefix("Speaker1:").trim()
                trimmed.startsWith("Speaker2:") -> trimmed.removePrefix("Speaker2:").trim()
                else -> continue
            }
            if (spoken.isBlank()) continue
            out.write(speakChunkWithCartesia(spoken, cartesiaKey, "female", cartesiaKey2))
        }
        return out.toByteArray()
    }

    /** وقفات لأسلوب السرد القصصي في Azure (SSML) — وقفة أطول بعد نهاية الجملة ووقفة قصيرة بعد الفاصلة، عشان الراوي يبان هادي وطبيعي. النص متحوّل لـ XML الأول فالوسوم دي سليمة. */
    private fun storyBreaks(escaped: String): String =
        escaped.replace(Regex("([.!؟])\\s+"), "$1<break time='500ms'/> ")
            .replace(Regex("([،؛])\\s*"), "$1<break time='250ms'/> ")

    private fun escapeXml(text: String): String =
        text.replace("&", "&amp;").replace("<", "&lt;").replace(">", "&gt;")

    private suspend fun speakChunk(
        chunk: String,
        voiceName: String,
        languageCode: String,
        style: String,
        apiKey: String,
        model: String = TTS_MODEL
    ): ByteArray {
        val fullText = stylePrefix(style, languageCode) + chunk
        val json = gson.toJson(
            GenerateRequest(
                contents = listOf(Content(parts = listOf(Part(text = fullText)))),
                generationConfig = GenerationConfig(
                    responseModalities = listOf("AUDIO"),
                    speechConfig = SpeechConfig(
                        voiceConfig = VoiceConfig(PrebuiltVoiceConfig(voiceName)),
                        languageCode = languageCode
                    )
                )
            )
        )
        val request = Request.Builder()
            .url("https://generativelanguage.googleapis.com/v1beta/models/$model:generateContent?key=$apiKey")
            .post(json.toRequestBody("application/json".toMediaType()))
            .build()
        // توليد الصوت العادي من Gemini كان بيروح من طريق Retrofit، والطلب المعلق فيه
        // مبيتقطعش بزرار "إيقاف" ومبيتبدلش للبديل لو Gemini علّق من غير رد — فالتطبيق
        // كان بيستنى لحد 120 ثانية على الفاضي. دلوقتي بنستخدم نفس الطريق القابل
        // للإلغاء اللي بيستخدمه باقي المزودين (Build 30)، ولو Gemini مردّش خلال
        // 90 ثانية بنعتبره فشل وبنبدّل تلقائيًا للمزوّد اللي بعده.
        // (Build 51: كانت 40 ثانية، لكن فيديو ميمو في 2026-11-29 بيّن إن Gemini بيعلّق
        // أكتر من 40 ثانية على كل مقطع (0 من 20 في 45 ثانية) والبدلاء رصيدهم خلص،
        // فالتبديل السريع بقى معناه فشل مؤكد — 90 ثانية بتدي المقطع البطيء فرصة يخلص.)
        try {
            return withTimeout(90_000) {
                withContext(Dispatchers.IO) {
                    http.newCall(request).executeCancellable().use { resp ->
                        if (resp.code == 429) {
                            val body = try { resp.body?.string().orEmpty() } catch (e: Exception) { "" }
                            throw geminiQuotaException(body)
                        }
                        if (resp.code == 503) throw ServiceOverloadedException()
                        if (!resp.isSuccessful) {
                            throwServiceError("خطأ من خدمة الصوت", resp.code, okHttpErrorDetail(resp))
                        }
                        val bodyString = resp.body?.string()
                            ?: throw IllegalStateException("الخدمة رجّعت صوت فاضي")
                        val data = gson.fromJson(bodyString, GenerateResponse::class.java)
                            .candidates?.firstOrNull()?.content?.parts
                            ?.firstOrNull { it.inlineData != null }?.inlineData?.data
                            ?: throw IllegalStateException("الخدمة رجّعت صوت فاضي")
                        Base64.decode(data, Base64.DEFAULT)
                    }
                }
            }
        } catch (e: TimeoutCancellationException) {
            throw ProviderFailureException("Gemini مردّش خلال 90 ثانية — بنكمّل مع البديل…")
        }
    }

    /**
     * توجيه نطق واضح بيتحط قبل كل مقطع، حسب اللهجة والستايل المختار —
     * بيخلي الصوت طبيعي وواضح بدل القراءة الآلية الجامدة.
     */
    private fun stylePrefix(style: String, languageCode: String): String {
        val egyptian = languageCode == "ar-EG"
        return when (style) {
            "poetry" -> if (egyptian)
                "ألقِ الأبيات التالية باللهجة المصرية بإلقاء شعري بطيء وواضح، مع وقفة قصيرة بعد كل بيت:\n"
            else
                "ألقِ الأبيات التالية باللغة العربية الفصحى بإلقاء شعري بطيء وواضح، مع وقفة قصيرة بعد كل بيت:\n"
            // Build 45: إعادة بناء بنفس الكود (نسخة جديدة بعد مشكلة تثبيت Build 44)
            "story" -> if (egyptian)
                "احكِ النص التالي باللهجة المصرية بصوت راوٍ هادئ ودافئ زي الحكواتي: اقرأ على مهلك، وقف وقفة قصيرة بعد الفاصلة ووقفة أطول بعد النقطة، واخفض صوتك في المشاهد الحزينة والجادة، وارفعه في الحماس والأسئلة والمفاجآت، واهمس شوية في الأسرار واللحظات المشوقة، وغيّر نبرتك لكل شخصية بتتكلم، وأكّد على الكلمات اللي فيها مشاعر، ومتستعجلش ومتقراش بنبرة واحدة مسطحة:\n"
            else
                "احكِ النص التالي باللغة العربية الفصحى بصوت راوٍ هادئ ودافئ زي الحكواتي: اقرأ على مهلك، وقف وقفة قصيرة بعد الفاصلة ووقفة أطول بعد النقطة، واخفض صوتك في المشاهد الحزينة والجادة، وارفعه في الحماس والأسئلة والمفاجآت، واهمس شوية في الأسرار واللحظات المشوقة، وغيّر نبرتك لكل شخصية بتتكلم، وأكّد على الكلمات اللي فيها مشاعر، ومتستعجلش ومتقراش بنبرة واحدة مسطحة:\n"
            else -> if (egyptian)
                "اقرأ النص التالي بصوت طبيعي واضح باللهجة المصرية، بنبرة هادئة ومخارج حروف سليمة:\n"
            else
                "اقرأ النص التالي باللغة العربية الفصحى بصوت واضح وطبيعي، بنبرة هادئة ومخارج حروف سليمة:\n"
        }
    }

    fun splitTextForTts(text: String, style: String, maxChars: Int = MAX_TTS_CHARS): List<String> {
        val normalized = text.replace("\r\n", "\n")
        val pieces = if (style == "poetry") {
            normalized.split("\n").filter { it.isNotBlank() }
        } else {
            normalized.split(Regex("(?<=[.!؟\n])\\s+")).filter { it.isNotBlank() }
        }
        val chunks = mutableListOf<String>()
        val cur = StringBuilder()
        for (piece in pieces) {
            if (cur.length + piece.length + 1 > maxChars && cur.isNotEmpty()) {
                chunks.add(cur.toString().trim())
                cur.clear()
            }
            if (cur.isNotEmpty()) cur.append(if (style == "poetry") "\n" else " ")
            cur.append(piece)
        }
        if (cur.isNotEmpty()) chunks.add(cur.toString().trim())
        return chunks.ifEmpty { listOf(text) }
    }

    // ---------------- قراءة نص من صورة ----------------

    suspend fun ocrImage(
        bitmap: Bitmap,
        apiKey: String,
        ocrSpaceApiKey: String = "",
        reader: String = "auto",
        onStatus: ((String) -> Unit)? = null
    ): Result<String> {
        if (apiKey.isBlank() && ocrSpaceApiKey.isBlank()) {
            return Result.failure(IllegalStateException("لا يوجد مفتاح — أدخل مفتاح Gemini أو OCR.space من الإعدادات أولاً."))
        }
        // ترتيب القراءة: المختار يدويًا الأول، وبعدين التاني لو فشل (نفس نمط مزودات الصوت والتفريغ).
        val order = if (reader == "ocrspace" && ocrSpaceApiKey.isNotBlank()) listOf("ocrspace", "gemini") else listOf("gemini", "ocrspace")
        var lastError: Exception? = null
        for (which in order) {
            if (which == "gemini") {
                if (apiKey.isBlank()) continue
                try {
                    val text = try {
                        ocrImageOnce(bitmap, apiKey)
                    } catch (e: ServiceOverloadedException) {
                        // موديل الرؤية مفيهوش مزود بديل — نعيد المحاولة مرة واحدة بعد 65 ثانية (نفس نمط البودكاست).
                        onStatus?.invoke("Gemini مشغول دلوقتي — هنستنى شوية ونحاول تاني…")
                        delay(65_000)
                        ocrImageOnce(bitmap, apiKey)
                    }
                    return Result.success(text.trim())
                } catch (e: Exception) {
                    if (e is CancellationException) throw e
                    lastError = e
                }
            } else {
                if (ocrSpaceApiKey.isBlank()) continue
                val fallback = try {
                    ocrWithOcrSpace(bitmap, ocrSpaceApiKey.trim())
                } catch (ce: CancellationException) {
                    // إلغاء المستخدم يعدّي؛ مهلة OCR.space بس هي اللي تتعامل كفشل عادي.
                    if (ce !is TimeoutCancellationException) throw ce
                    null
                } catch (ignored: Exception) {
                    null
                }
                if (!fallback.isNullOrBlank()) return Result.success(fallback.trim())
            }
        }
        val e = lastError
        return if (e is RateLimitException) {
            val msg = if (e is ServiceOverloadedException) {
                "Gemini مشغول دلوقتي من كتر الطلب — استنى شوية وجرّب تاني."
            } else {
                "وصلت للحد المجاني — جرّب تاني بعد شوية."
            }
            Result.failure(IllegalStateException(msg))
        } else {
            Result.failure(IllegalStateException("مش قادر أقرأ الصورة: ${e?.message ?: ""}"))
        }
    }

    /** قراءة نص من صورة عبر OCR.space (قارئ خارجي مجاني — احتياطي لما Gemini يفشل).
     * تم التحقق منه 2026-11-28: بيقرأ العربي صح بمحرك 1 ولغة eng
     * (قيمة ara مرفوضة E201 حتى بمحرك 1 مع المفتاح التجريبي، وeng بتقرأ العربي عادي). */
    private suspend fun ocrWithOcrSpace(bitmap: Bitmap, apiKey: String): String {
        // الخطة المجانية بتقبل صور أقل من 1 ميجا — نصغّر الصورة لحد ما تدخل.
        var width = minOf(bitmap.width, 1600)
        var quality = 80
        var bytes: ByteArray
        while (true) {
            val h = (width.toFloat() / bitmap.width * bitmap.height).toInt().coerceAtLeast(1)
            val scaled = Bitmap.createScaledBitmap(bitmap, width, h, true)
            val stream = ByteArrayOutputStream()
            scaled.compress(Bitmap.CompressFormat.JPEG, quality, stream)
            bytes = stream.toByteArray()
            if (bytes.size <= 1_000_000 || (width <= 800 && quality <= 50)) break
            if (quality > 50) quality -= 10 else width = (width * 0.8).toInt()
        }
        val body = MultipartBody.Builder()
            .setType(MultipartBody.FORM)
            .addFormDataPart("apikey", apiKey)
            .addFormDataPart("language", "eng")
            .addFormDataPart("OCREngine", "1")
            .addFormDataPart("scale", "true")
            .addFormDataPart("isOverlayRequired", "false")
            .addFormDataPart("file", "page.jpg", bytes.toRequestBody("image/jpeg".toMediaType()))
            .build()
        val request = Request.Builder()
            .url(OCR_SPACE_URL)
            .post(body)
            .build()
        val respText = try {
            withTimeout(60_000) {
                http.newCall(request).executeCancellable().use { resp ->
                    if (!resp.isSuccessful) throw IllegalStateException("خطأ من OCR.space (${resp.code})")
                    resp.body?.string().orEmpty()
                }
            }
        } catch (e: TimeoutCancellationException) {
            throw IllegalStateException("OCR.space مردّش خلال 60 ثانية")
        }
        val json = JSONObject(respText)
        if (json.optInt("OCRExitCode", 0) != 1) {
            val err = json.optJSONArray("ErrorMessage")?.optString(0)?.takeIf { it.isNotBlank() } ?: "خطأ غير معروف"
            throw IllegalStateException("خطأ من OCR.space: $err")
        }
        return json.optJSONArray("ParsedResults")?.optJSONObject(0)?.optString("ParsedText").orEmpty().trim()
    }

    /** قراءة نص من صورة — محاولة واحدة. 429 → حد مجاني، 503 → ضغط على الخدمة. */
    private suspend fun ocrImageOnce(bitmap: Bitmap, apiKey: String): String {
        val targetWidth = minOf(bitmap.width, 2048)
        val targetHeight = (targetWidth.toFloat() / bitmap.width * bitmap.height).toInt().coerceAtLeast(1)
        val scaled = Bitmap.createScaledBitmap(bitmap, targetWidth, targetHeight, true)
        val stream = ByteArrayOutputStream()
        scaled.compress(Bitmap.CompressFormat.JPEG, 85, stream)
        val b64 = Base64.encodeToString(stream.toByteArray(), Base64.NO_WRAP)
        val body = GenerateRequest(
            contents = listOf(
                Content(
                    parts = listOf(
                        Part(inlineData = InlineData("image/jpeg", b64)),
                        Part(text = "استخرج كل النص العربي الموجود في الصورة حرفيًا كما هو، دون تلخيص أو إضافة أو ترجمة.")
                    )
                )
            )
        )
        val resp = withContext(Dispatchers.IO) {
            api.generateContent(VISION_MODEL, apiKey, body)
        }
        if (resp.code() == 429) throw RateLimitException()
        if (resp.code() == 503) throw ServiceOverloadedException()
        if (!resp.isSuccessful) {
            throw IllegalStateException("خطأ من الخدمة (${resp.code()})${serviceErrorDetail(resp)}")
        }
        return resp.body()?.candidates?.firstOrNull()?.content?.parts
            ?.mapNotNull { it.text }
            ?.joinToString("") ?: ""
    }

    // ---------------- فحص التحديث (Build 53) ----------------
    /** نتيجة فحص التحديث من GitHub. */
    data class UpdateInfo(val available: Boolean, val tag: String, val downloadUrl: String)

    /** يفحص لو فيه نسخة جديدة على GitHub — بمقارنة تاريخ أحدث إصدار مع تاريخ
     *  البناء الحالي (BUILD_DATE)، لأن رقم النسخة ثابت (versionCode 1) ومينفعش
     *  نعتمد عليه. فشل الشبكة أو الـ API بيرجع Result.failure — مش بيقتل التطبيق. */
    suspend fun checkForUpdate(): Result<UpdateInfo> {
        return try {
            val request = Request.Builder()
                .url("https://api.github.com/repos/mohamed44Arafa/Memo-studio-/releases/latest")
                // هيدر متصفح عادي — من غير Accept بتاع الـ API (الـ API بيرجع 406/403
                // متقطع مع الهيدر ده، وصفحة الإصدارات نفسها بتتقرأ كويس من غيره).
                .addHeader(
                    "User-Agent",
                    "Mozilla/5.0 (Windows NT 10.0; Win64; x64) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/120.0.0.0 Safari/537.36"
                )
                .get()
                .build()
            val pair = withTimeoutOrNull(30_000) {
                withContext(Dispatchers.IO) {
                    http.newCall(request).executeCancellable().use { resp ->
                        if (!resp.isSuccessful) return@use null
                        val json = JSONObject(resp.body?.string().orEmpty())
                        val tag = json.optString("tag_name", "")
                        val publishedAt = json.optString("published_at", "")
                        if (tag.isBlank() || publishedAt.isBlank()) null else tag to publishedAt
                    }
                }
            } ?: return Result.failure(IllegalStateException("تعذّر التحقق — جرّب تاني"))
            val (tag, publishedAt) = pair
            val latestDate = publishedAt.take(10) // "2026-12-01" من "2026-12-01T12:00:00Z"
            if (latestDate > BUILD_DATE) {
                Result.success(
                    UpdateInfo(
                        true, tag,
                        "https://github.com/mohamed44Arafa/Memo-studio-/releases/download/$tag/app-debug.apk"
                    )
                )
            } else {
                Result.success(UpdateInfo(false, tag, ""))
            }
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            Result.failure(IllegalStateException("تعذّر التحقق — جرّب تاني"))
        }
    }
}
