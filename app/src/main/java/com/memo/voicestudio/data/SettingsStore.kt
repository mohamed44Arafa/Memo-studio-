package com.memo.voicestudio.data

import android.content.Context
import android.content.SharedPreferences
import androidx.security.crypto.EncryptedSharedPreferences
import androidx.security.crypto.MasterKeys

/**
 * الإعدادات محفوظة على جهاز المستخدم فقط، والمفتاح محفوظ مشفّر
 * (EncryptedSharedPreferences) ولا يُرسل لأي مكان غير Google Gemini.
 */
class SettingsStore(context: Context) {

    /**
     * التخزين المشفّر ممكن يفشل على بعض الأجهزة (مشكلة في KeyStore) — وده
     * كان بيقتل التطبيق عند الفتح لأن SettingsStore بيتعمل في الـ constructor
     * بتاع الـ ViewModel. لو التشفير فشل، نستخدم تخزين عادي بدل ما التطبيق
     * يقفل (المفاتيح المحفوظة في التخزين المشفّر مش هتتنقل، فالمستخدم ممكن
     * يحتاج يدخلها تاني — بس التطبيق هيفتح).
     */
    private val prefs: SharedPreferences = try {
        EncryptedSharedPreferences.create(
            "memo_voice_prefs",
            MasterKeys.getOrCreate(MasterKeys.AES256_GCM_SPEC),
            context,
            EncryptedSharedPreferences.PrefKeyEncryptionScheme.AES256_SIV,
            EncryptedSharedPreferences.PrefValueEncryptionScheme.AES256_GCM
        )
    } catch (e: Exception) {
        context.getSharedPreferences("memo_voice_prefs_plain", Context.MODE_PRIVATE)
    }

    var apiKey: String
        get() = prefs.getString("api_key", "") ?: ""
        set(value) = prefs.edit().putString("api_key", value).apply()

    /** مفتاح Gemini التاني (اختياري — من حساب تاني؛ بيتجرّب لو الأول خلّص ليمته). (Build 56) */
    var apiKey2: String
        get() = prefs.getString("api_key_2", "") ?: ""
        set(value) = prefs.edit().putString("api_key_2", value).apply()

    /** "female" أو "male" */
    var gender: String
        get() = prefs.getString("gender", "female") ?: "female"
        set(value) = prefs.edit().putString("gender", value).apply()

    /** "egyptian" أو "fusha" */
    var language: String
        get() = prefs.getString("language", "egyptian") ?: "egyptian"
        set(value) = prefs.edit().putString("language", value).apply()

    /** "normal" أو "poetry" أو "story" أو "podcast" */
    var style: String
        get() = prefs.getString("style", "normal") ?: "normal"
        set(value) = prefs.edit().putString("style", value).apply()

    /** مفتاح Groq المجاني (احتياطي للتفريغ) */
    var groqApiKey: String
        get() = prefs.getString("groq_api_key", "") ?: ""
        set(value) = prefs.edit().putString("groq_api_key", value).apply()

    /** مفتاح Groq التاني (اختياري — من حساب تاني). (Build 56) */
    var groqApiKey2: String
        get() = prefs.getString("groq_api_key_2", "") ?: ""
        set(value) = prefs.edit().putString("groq_api_key_2", value).apply()

    /** مفتاح Azure Speech (احتياطي للصوت) */
    var azureApiKey: String
        get() = prefs.getString("azure_api_key", "") ?: ""
        set(value) = prefs.edit().putString("azure_api_key", value).apply()

    /** منطقة Azure (مثال: westeurope) */
    var azureRegion: String
        get() = prefs.getString("azure_region", "westeurope") ?: "westeurope"
        set(value) = prefs.edit().putString("azure_region", value).apply()

    /** مفتاح Deepgram (احتياطي ثاني للتفريغ) */
    var deepgramApiKey: String
        get() = prefs.getString("deepgram_api_key", "") ?: ""
        set(value) = prefs.edit().putString("deepgram_api_key", value).apply()

    /** مفتاح Deepgram التاني (اختياري — من حساب تاني). (Build 56) */
    var deepgramApiKey2: String
        get() = prefs.getString("deepgram_api_key_2", "") ?: ""
        set(value) = prefs.edit().putString("deepgram_api_key_2", value).apply()

    /** مفتاح ElevenLabs (احتياطي ثاني للصوت) */
    var elevenLabsApiKey: String
        get() = prefs.getString("elevenlabs_api_key", "") ?: ""
        set(value) = prefs.edit().putString("elevenlabs_api_key", value).apply()

    /** مفتاح ElevenLabs التاني (اختياري — من حساب تاني). (Build 56) */
    var elevenLabsApiKey2: String
        get() = prefs.getString("elevenlabs_api_key_2", "") ?: ""
        set(value) = prefs.edit().putString("elevenlabs_api_key_2", value).apply()

    /** مفتاح Cartesia (احتياطي ثالث للصوت) */
    var cartesiaApiKey: String
        get() = prefs.getString("cartesia_api_key", "") ?: ""
        set(value) = prefs.edit().putString("cartesia_api_key", value).apply()

    /** مفتاح Cartesia التاني (اختياري — من حساب تاني). (Build 56) */
    var cartesiaApiKey2: String
        get() = prefs.getString("cartesia_api_key_2", "") ?: ""
        set(value) = prefs.edit().putString("cartesia_api_key_2", value).apply()

    /** مفتاح OpenRouter (بديل تالت لكتابة حوار البودكاست — موديلات مجانية). (Build 56) */
    var openRouterApiKey: String
        get() = prefs.getString("openrouter_api_key", "") ?: ""
        set(value) = prefs.edit().putString("openrouter_api_key", value).apply()

    /** مفتاح OCR.space (قارئ احتياطي لصور الـ PDF — مجاني، ٢٥ ألف قراءة في الشهر) */
    var ocrSpaceApiKey: String
        get() = prefs.getString("ocrspace_api_key", "") ?: ""
        set(value) = prefs.edit().putString("ocrspace_api_key", value).apply()

    /** اسم صوت Gemini المختار (من قائمة الأصوات الرسمية) */
    var voiceName: String
        get() = prefs.getString("voice_name", "") ?: ""
        set(value) = prefs.edit().putString("voice_name", value).apply()

    /** مزود التفريغ المختار يدويًا: "auto" أو "gemini" أو "groq" أو "deepgram" */
    var transcriptionProvider: String
        get() = prefs.getString("transcription_provider", "auto") ?: "auto"
        set(value) = prefs.edit().putString("transcription_provider", value).apply()

    /** مزود الصوت المختار يدويًا: "auto" أو "gemini" أو "edge" أو "voicetut" أو "offline" أو "azure" أو "elevenlabs" أو "cartesia" أو "system" */
    var voiceProvider: String
        get() = prefs.getString("voice_provider", "auto") ?: "auto"
        set(value) = prefs.edit().putString("voice_provider", value).apply()

    /** صوت VoiceTuT المختار (اسم إنجليزي من الـ 19 صوت) — فاضي = افتراضي النوع (محمد/ياسمين). (Build 59) */
    var voiceTutSpeaker: String
        get() = prefs.getString("voicetut_speaker", "") ?: ""
        set(value) = prefs.edit().putString("voicetut_speaker", value).apply()

    /** حزمة "من غير نت" مفعّلة ولا لأ (Build 60) — التفريغ والصوت من غير نت
     *  بيشتغلوا بس لو دي مفعّلة والموديلات متحمّلة. */
    var offlinePackEnabled: Boolean
        get() = prefs.getBoolean("offline_pack_enabled", false)
        set(value) = prefs.edit().putBoolean("offline_pack_enabled", value).apply()

    /** اتعرض اقتراح «اختار صوت من غير نت» بعد تحميل الحزمة ولا لسه (Build 65) —
     *  بيظهر مرة واحدة بس بعد أول تحميل ناجح للحزمة. */
    var offlineVoicePromptShown: Boolean
        get() = prefs.getBoolean("offline_voice_prompt_shown", false)
        set(value) = prefs.edit().putBoolean("offline_voice_prompt_shown", value).apply()

    /** عدد حروف مقطع الصوت الواحد (1500 / 2500 / 3500 / 5000) — الافتراضي 2500. (Build 53) */
    var ttsChunkChars: Int
        get() = prefs.getInt("tts_chunk_chars", 2500)
        set(value) = prefs.edit().putInt("tts_chunk_chars", value).apply()

    /** قارئ الصور المختار يدويًا: "auto" أو "gemini" أو "ocrspace" */
    var ocrReader: String
        get() = prefs.getString("ocr_reader", "auto") ?: "auto"
        set(value) = prefs.edit().putString("ocr_reader", value).apply()

    /** آخر مزوّد صوت نجح في التوليد — بيتجرّب الأول في الوضع التلقائي عشان منستناش على مزوّد معلّق. */
    var lastWorkingVoiceProvider: String
        get() = prefs.getString("last_working_voice_provider", "") ?: ""
        set(value) = prefs.edit().putString("last_working_voice_provider", value).apply()

    /** التفريغ الحالي محفوظ داخل التطبيق (يظهر تاني لما التطبيق يتفتح) — مش داونلود. */
    var isTranscriptionSaved: Boolean
        get() = prefs.getBoolean("transcription_saved", false)
        set(value) = prefs.edit().putBoolean("transcription_saved", value).apply()

    /** الصوت الحالي محفوظ داخل التطبيق (يظهر تاني لما التطبيق يتفتح) — مش داونلود. */
    var isAudioSaved: Boolean
        get() = prefs.getBoolean("audio_saved", false)
        set(value) = prefs.edit().putBoolean("audio_saved", value).apply()
}
