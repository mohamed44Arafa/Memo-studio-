package com.memo.voicestudio.data

import android.content.Context
import android.content.SharedPreferences
import java.time.LocalDateTime
import java.time.YearMonth
import java.time.format.DateTimeFormatter

/**
 * عدّادات استهلاك المزودين (Build 54) — عشان ميمو يشوف جنب كل مزوّد استهلك قد إيه.
 *
 * العدّاد محلي: بيحسب اللي بيعدّي من البرنامج بس، مش اللي بتستخدمه برّه البرنامج
 * (Gemini وGroq وCartesia وDeepgram مفيهوش API بسيط للرصيد الحقيقي).
 * الاستثناء ElevenLabs: رصيده الحقيقي بيتجاب من السيرفر (GET /v1/user)
 * في GeminiRepository.fetchElevenLabsBalance — مش من العدّاد ده.
 *
 * الحدود (من صفحات حساب ميمو نفسه، 2026-12-01):
 * - Gemini TTS: كل موديل 10 طلبات/يوم (2.5 و3.8 و3.8 لايت و3.1)
 * - Gemini تفريغ: ~25 طلب/يوم
 * - Groq تفريغ: 8 ساعات صوت/يوم
 * - Cartesia صوت: 20,000 حرف/شهر
 * - Deepgram تفريغ: رصيد 200 دولار مرة واحدة (بنعدّ الطلبات بس)
 *
 * "اليوم" عند Gemini بيبدأ 10:00 الصبح بتوقيت مصر (نص الليل بتوقيت المحيط الهادي)،
 * فمفتاح اليوم بيتحسب على أساس 10:00 مش 00:00.
 *
 * العدّادات مش أسرار، فالتخزين عادي (SharedPreferences) مش مشفّر — ومفيش
 * تصفير تلقائي لما المفتاح يتغيّر: مفتاح جديد في نفس الحساب/المشروع بيشارك
 * نفس الليمت، فالتصفير التلقائي كان هيقلّل العدّ. التصفير يدوي بس من الإعدادات.
 */
class UsageStore(context: Context) {

    private val prefs: SharedPreferences =
        context.getSharedPreferences("memo_voice_usage", Context.MODE_PRIVATE)

    companion object {
        const val GEMINI_TTS_DAILY_LIMIT = 10
        const val GEMINI_TRANSCRIBE_DAILY_LIMIT = 25
        const val GROQ_DAILY_SECONDS = 8L * 60L * 60L // 8 ساعات صوت في اليوم
        const val GROQ_DAILY_MINUTES = 480L
        const val CARTESIA_MONTHLY_LIMIT = 20000
        const val ELEVENLABS_MONTHLY_LIMIT = 10000

        /**
         * مفتاح "اليوم" لتاريخ/وقت معيّن — اليوم بيبدأ 10:00 (بتوقيت الجهاز، القاهرة).
         * قبل 10:00 الصبح يبقى لسه يوم امبارح (يعني ليمت امبارح لسه شغال لحد 10:00).
         * (منطق خالص من غير Android — متنسخ حرفيًا في /tmp/verify54usage للفحص المعزول.)
         */
        fun dayKeyFor(now: LocalDateTime): String {
            val date = if (now.hour < 10) now.toLocalDate().minusDays(1) else now.toLocalDate()
            return date.format(DateTimeFormatter.ISO_LOCAL_DATE)
        }

        /** مفتاح "الشهر" — "yyyy-MM" (تقريبي للتجديد الشهري اللي حوالين 26-27). */
        fun monthKeyFor(now: LocalDateTime): String =
            YearMonth.from(now).format(DateTimeFormatter.ofPattern("yyyy-MM"))

        /** المتبقي من الليمت — عمره ما يبقى سالب (لو الاستهلاك عدّى الليمت يبقى 0). */
        fun remaining(limit: Int, used: Int): Int = (limit - used).coerceAtLeast(0)
        fun remainingLong(limit: Long, used: Long): Long = (limit - used).coerceAtLeast(0L)

        /** اسم مختصر للموديل يظهر في سطر الاستهلاك (الاسم الكامل طويل على شاشة موبايل). */
        fun ttsModelShortName(model: String): String = when (model) {
            GeminiRepository.TTS_MODEL -> "2.5 فلاش"
            GeminiRepository.TTS_MODEL_38 -> "3.8 فلاش"
            GeminiRepository.TTS_MODEL_38_LITE -> "3.8 فلاش لايت"
            GeminiRepository.TTS_MODEL_31 -> "3.1 فلاش"
            else -> model
        }

        /** قرار قبول رد رصيد ElevenLabs: لازم الرقمين يكونوا موجودين (>= 0) وإلا الرد ناقص. */
        fun parseBalancePair(used: Int, limit: Int): Pair<Int, Int>? =
            if (used < 0 || limit < 0) null else used to limit
    }

    private fun dayKey(): String = dayKeyFor(LocalDateTime.now())
    private fun monthKey(): String = monthKeyFor(LocalDateTime.now())

    @Synchronized
    private fun addInt(key: String, delta: Int) {
        prefs.edit().putInt(key, prefs.getInt(key, 0) + delta).apply()
    }

    @Synchronized
    private fun addLong(key: String, delta: Long) {
        prefs.edit().putLong(key, prefs.getLong(key, 0L) + delta).apply()
    }

    /** مقطع صوت نجح من موديل Gemini معيّن — يتعدّ مرة واحدة بس لكل طلب ناجح.
     *  (Build 56: العدّ لكل مفتاح لوحده — الليمت 10/يوم لكل موديل ولكل مفتاح.
     *  المفتاح 1 بيستخدم نفس مفتاح التخزين القديم عشان عدّ النهاردة ميضيعش.) */
    fun recordGeminiTts(model: String, keyIndex: Int = 1) =
        addInt("gemini_tts_${if (keyIndex == 2) "k2_" else ""}${model}_${dayKey()}", 1)
    fun geminiTtsCount(model: String, keyIndex: Int = 1): Int =
        prefs.getInt("gemini_tts_${if (keyIndex == 2) "k2_" else ""}${model}_${dayKey()}", 0)

    /** تفريغ نجح بـ Gemini (طلب واحد، حتى لو كان إعادة محاولة — دي طلبات حقيقية على الليمت). */
    fun recordGeminiTranscription() = addInt("gemini_transcribe_${dayKey()}", 1)
    fun geminiTranscriptionCount(): Int =
        prefs.getInt("gemini_transcribe_${dayKey()}", 0)

    /** تفريغ نجح بـ Groq — بنعدّ ثواني الصوت اللي اتبعتت فعلاً (الليمت 8 ساعات/يوم). */
    fun recordGroqSeconds(seconds: Long) {
        if (seconds > 0) addLong("groq_seconds_${dayKey()}", seconds)
    }
    fun groqSecondsToday(): Long = prefs.getLong("groq_seconds_${dayKey()}", 0L)
    fun groqMinutesToday(): Long = groqSecondsToday() / 60

    /** تفريغ نجح بـ Deepgram — بنعدّ الطلبات (الرصيد 200 دولار مرة واحدة، مش ليمت يومي). */
    fun recordDeepgramRequest() = addInt("deepgram_requests_${dayKey()}", 1)
    fun deepgramRequestsToday(): Int =
        prefs.getInt("deepgram_requests_${dayKey()}", 0)

    /** مقطع صوت نجح بـ Cartesia — بنعدّ الحروف اللي اتبعتت فعلاً (الليمت 20 ألف/شهر). */
    fun recordCartesiaChars(chars: Int) {
        if (chars > 0) addInt("cartesia_chars_${monthKey()}", chars)
    }
    fun cartesiaCharsThisMonth(): Int =
        prefs.getInt("cartesia_chars_${monthKey()}", 0)

    /** حوار بودكاست اتكتب بـ OpenRouter (بديل تالت لما Gemini وGroq يفشلوا) — بنعدّ الطلبات (الليمت 50/يوم للموديلات المجانية). (Build 56) */
    fun recordOpenRouterScriptRequest() = addInt("openrouter_script_${dayKey()}", 1)
    fun openRouterScriptRequestsToday(): Int =
        prefs.getInt("openrouter_script_${dayKey()}", 0)

    /** مقطع صوت نجح بـ VoiceTuT — بنعدّ الطلبات (صفحة تجربة مجانية، من غير ليمت معلن — ممكن تنام أو تخلص حصتها). (Build 58) */
    fun recordVoiceTutRequest() = addInt("voicetut_requests_${dayKey()}", 1)
    fun voiceTutRequestsToday(): Int =
        prefs.getInt("voicetut_requests_${dayKey()}", 0)

    /** تصفير كل العدّادات (يدوي بس — لما ميمو يغيّر مفتاح ويحب يبدأ العدّ من صفر). */
    fun resetAll() {
        prefs.edit().clear().apply()
    }
}
