package com.memo.voicestudio.ui

import android.app.Application
import android.content.ContentValues
import android.content.Context
import android.graphics.Bitmap
import android.media.MediaPlayer
import android.net.Uri
import android.os.Build
import android.os.Environment
import android.provider.MediaStore
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.text.input.TextFieldValue
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import com.memo.voicestudio.TranscriptionService
import com.memo.voicestudio.TranscriptionStore
import com.memo.voicestudio.SpeechStore
import com.memo.voicestudio.data.AudioUtils
import com.memo.voicestudio.data.GeminiRepository
import com.memo.voicestudio.data.VoiceTutTts
import com.memo.voicestudio.data.PdfText
import com.memo.voicestudio.data.SettingsStore
import com.memo.voicestudio.data.YouTubeCaptions
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.Job
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.flow.collect
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.File
import java.util.concurrent.atomic.AtomicBoolean

class MainViewModel(application: Application) : AndroidViewModel(application) {

    private val settings = SettingsStore(application)
    private val repo = GeminiRepository(application)

    // ---------- الإعدادات ----------
    var apiKey by mutableStateOf(settings.apiKey)
        private set
    var gender by mutableStateOf(settings.gender)
        private set
    var language by mutableStateOf(settings.language)
        private set
    var style by mutableStateOf(settings.style)
        private set
    var voiceName by mutableStateOf(settings.voiceName.ifBlank { defaultVoice() })
        private set
    /** (Build 59: صوت VoiceTuT المختار — اسم إنجليزي من الـ 19 صوت، أو فاضي للافتراضي حسب النوع.) */
    var voiceTutSpeaker by mutableStateOf(settings.voiceTutSpeaker)
        private set
    var groqApiKey by mutableStateOf(settings.groqApiKey)
        private set
    /** (Build 56: المفتاح التاني لكل مزود — من حساب تاني، اختياري.) */
    var apiKey2 by mutableStateOf(settings.apiKey2)
        private set
    var groqApiKey2 by mutableStateOf(settings.groqApiKey2)
        private set
    var deepgramApiKey2 by mutableStateOf(settings.deepgramApiKey2)
        private set
    var elevenLabsApiKey2 by mutableStateOf(settings.elevenLabsApiKey2)
        private set
    var cartesiaApiKey2 by mutableStateOf(settings.cartesiaApiKey2)
        private set
    var openRouterApiKey by mutableStateOf(settings.openRouterApiKey)
        private set
    var azureApiKey by mutableStateOf(settings.azureApiKey)
        private set
    var azureRegion by mutableStateOf(settings.azureRegion)
        private set
    var deepgramApiKey by mutableStateOf(settings.deepgramApiKey)
        private set
    var elevenLabsApiKey by mutableStateOf(settings.elevenLabsApiKey)
        private set
    var cartesiaApiKey by mutableStateOf(settings.cartesiaApiKey)
        private set
    var ocrSpaceApiKey by mutableStateOf(settings.ocrSpaceApiKey)
        private set
    var ocrReader by mutableStateOf(settings.ocrReader)
        private set
    var transcriptionProvider by mutableStateOf(settings.transcriptionProvider)
        private set
    var voiceProvider by mutableStateOf(settings.voiceProvider)
        private set
    /** (Build 60: حزمة "من غير نت" — مفعّلة من الإعدادات ولا لأ.) */
    var offlinePackEnabled by mutableStateOf(settings.offlinePackEnabled)
        private set
    /** الحزمة متحمّلة على الموبايل (كل الموديلات موجودة وكاملة). */
    var offlinePackDownloaded by mutableStateOf(false)
        private set
    /** الحزمة القديمة موجودة والجديدة لسه — محتاجة تحديث (Build 65). */
    var offlineNeedsUpgrade by mutableStateOf(false)
        private set
    /** تحميل الحزمة شغال دلوقتي. */
    var offlineDownloading by mutableStateOf(false)
        private set
    /** تقدّم التحميل 0..1. */
    var offlineDownloadProgress by mutableStateOf(0f)
        private set
    /** رسالة حالة التحميل (بتتحدث مع كل خطوة). */
    var offlineDownloadStatus by mutableStateOf<String?>(null)
        private set
    /** فيه إنترنت دلوقتي ولا لأ — بيتحدّث لما الشاشة تتفتح (Build 65). */
    var isOnline by mutableStateOf(true)
        private set
    /** تنبيه لما الصوت يطلع من مزوّد غير اللي المستخدم متوقعه (Build 65). */
    var voiceFallbackNotice by mutableStateOf<String?>(null)
        private set
    /** اقتراح اختيار صوت من غير نت بعد تحميل الحزمة — بيظهر مرة واحدة (Build 65). */
    var showOfflineVoicePrompt by mutableStateOf(false)
        private set
    /** نتيجة زر «جرّب الصوت من غير نت» في الإعدادات (Build 65). */
    var offlineVoiceTestResult by mutableStateOf<String?>(null)
        private set
    var isTestingOfflineVoice by mutableStateOf(false)
        private set
    /** كان توليد الصوت شغال في التحديث اللي فات ولا لأ — لكشف لحظة انتهائه (Build 65). */
    private var wasSpeaking = false
    /** مهمة تحميل الحزمة — بتتلغي لو المستخدم قفل الحزمة في النص. */
    private var offlineDownloadJob: Job? = null
    /** تحديث الحزمة القديمة اتحاول مرة واحدة في الجلسة دي (عشان ما يتعادش كل شاشة). */
    private var offlineUpgradeAttemptedThisSession = false
    /** المزوّد اللي شغال فعليًا دلوقتي في التفريغ/الصوت (من الـ repo) — للعرض في الشاشة. */
    var activeTransProvider by mutableStateOf("")
        private set
    var activeVoiceProvider by mutableStateOf("")
        private set
    var keyTest by mutableStateOf<String?>(null)
        private set
    var isTestingKey by mutableStateOf(false)
        private set
    /** (Build 56: نتيجة اختبار المفتاح التاني لكل مزود + OpenRouter.) */
    var key2Test by mutableStateOf<String?>(null)
        private set
    var isTestingKey2 by mutableStateOf(false)
        private set
    var groqKey2Test by mutableStateOf<String?>(null)
        private set
    var isTestingGroqKey2 by mutableStateOf(false)
        private set
    var deepgramKey2Test by mutableStateOf<String?>(null)
        private set
    var isTestingDeepgramKey2 by mutableStateOf(false)
        private set
    var elevenLabsKey2Test by mutableStateOf<String?>(null)
        private set
    var isTestingElevenLabsKey2 by mutableStateOf(false)
        private set
    var cartesiaKey2Test by mutableStateOf<String?>(null)
        private set
    var isTestingCartesiaKey2 by mutableStateOf(false)
        private set
    var openRouterKeyTest by mutableStateOf<String?>(null)
        private set
    var isTestingOpenRouterKey by mutableStateOf(false)
        private set
    var groqKeyTest by mutableStateOf<String?>(null)
        private set
    var isTestingGroqKey by mutableStateOf(false)
        private set
    var azureKeyTest by mutableStateOf<String?>(null)
        private set
    var isTestingAzureKey by mutableStateOf(false)
        private set
    var deepgramKeyTest by mutableStateOf<String?>(null)
        private set
    var isTestingDeepgramKey by mutableStateOf(false)
        private set
    var elevenLabsKeyTest by mutableStateOf<String?>(null)
        private set
    var isTestingElevenLabsKey by mutableStateOf(false)
        private set
    var cartesiaKeyTest by mutableStateOf<String?>(null)
        private set
    var isTestingCartesiaKey by mutableStateOf(false)
        private set
    var ocrSpaceKeyTest by mutableStateOf<String?>(null)
        private set
    var isTestingOcrSpaceKey by mutableStateOf(false)
        private set

    fun saveApiKey(value: String) {
        apiKey = value.trim()
        settings.apiKey = apiKey
    }

    /** (Build 56: حفظ المفتاح التاني لكل مزود + OpenRouter — من غير ما يمسّ المفتاح الأول.) */
    fun saveApiKey2(value: String) {
        apiKey2 = value.trim()
        settings.apiKey2 = apiKey2
    }

    fun saveGroqApiKey2(value: String) {
        groqApiKey2 = value
        settings.groqApiKey2 = value
    }

    fun saveDeepgramApiKey2(value: String) {
        deepgramApiKey2 = value
        settings.deepgramApiKey2 = value
    }

    fun saveElevenLabsApiKey2(value: String) {
        elevenLabsApiKey2 = value
        settings.elevenLabsApiKey2 = value
    }

    fun saveCartesiaApiKey2(value: String) {
        cartesiaApiKey2 = value
        settings.cartesiaApiKey2 = value
    }

    fun saveOpenRouterApiKey(value: String) {
        openRouterApiKey = value
        settings.openRouterApiKey = value
    }

    fun saveGroqApiKey(value: String) {
        groqApiKey = value
        settings.groqApiKey = value
    }

    fun saveAzureApiKey(value: String) {
        azureApiKey = value
        settings.azureApiKey = value
    }

    fun saveAzureRegion(value: String) {
        azureRegion = value
        settings.azureRegion = value
    }

    fun saveDeepgramApiKey(value: String) {
        deepgramApiKey = value
        settings.deepgramApiKey = value
    }

    fun saveElevenLabsApiKey(value: String) {
        elevenLabsApiKey = value
        settings.elevenLabsApiKey = value
    }

    fun saveCartesiaApiKey(value: String) {
        cartesiaApiKey = value
        settings.cartesiaApiKey = value
    }

    fun saveOcrSpaceApiKey(value: String) {
        ocrSpaceApiKey = value
        settings.ocrSpaceApiKey = value
    }

    fun saveTranscriptionProvider(value: String) {
        transcriptionProvider = value
        settings.transcriptionProvider = value
    }

    fun saveVoiceProvider(value: String) {
        voiceProvider = value
        settings.voiceProvider = value
    }

    /** حزمة "من غير نت" جاهزة: مفعّلة والموديلات متحمّلة (جديدة أو قديمة). (Build 60) */
    fun isOfflinePackReady(): Boolean =
        offlinePackEnabled && repo.offlinePack.isUsable()

    /** حدّث حالة النت (للّافتة «مفيش نت» في الشاشات) — بيتنده لما الشاشة تتفتح. (Build 65) */
    fun refreshConnectivity() {
        isOnline = repo.isOnline()
    }

    /** اسم الصوت الفعلي للعرض — من المزوّد اللي ولّد الصوت فعلاً، مش من الإعدادات.
     *  (Build 65: كان بيعرض «Charon» حتى لما الصوت طالع من Piper من غير نت.) */
    fun actualVoiceName(): String {
        val provider = activeVoiceProvider.ifBlank { effectiveVoiceProvider() }
        return GeminiRepository.actualVoiceDisplayName(provider, voiceName, gender, voiceTutSpeaker)
    }

    /** رسالة التنبيه لما الصوت الفعلي يختلف عن المتوقع، أو null لو مفيش مفاجأة. (Build 65) */
    private fun fallbackNoticeFor(actualProvider: String): String? {
        // من غير نت اللافتة بتشرح أصلاً إن الحزمة هي اللي شغالة — مفيش داعي لتنبيه تاني.
        if (!isOnline) return null
        val chosen = effectiveVoiceProvider()
        if (actualProvider == chosen) return null
        val actualName = GeminiRepository.providerDisplayName(actualProvider)
        return when (actualProvider) {
            "system", "offline" ->
                "⚠️ الصوت طلع من «$actualName» مش بصوت «$voiceName» — لأن Gemini مش شغال دلوقتي (ليمت أو عطل)."
            else -> if (chosen != "auto") {
                "⚠️ الصوت طلع من «$actualName» مش من «${GeminiRepository.providerDisplayName(chosen)}» اللي اخترته — لأن المزود اللي اخترته مش شغال دلوقتي."
            } else null
        }
    }

    /** اختار صوت من غير نت بعد تحميل الحزمة (من الاقتراح اللي بيظهر مرة واحدة). (Build 65) */
    fun chooseOfflineVoice() {
        showOfflineVoicePrompt = false
        saveVoiceProvider("offline")
    }

    /** اقفل اقتراح صوت من غير نت من غير ما تغيّر حاجة. (Build 65) */
    fun dismissOfflineVoicePrompt() {
        showOfflineVoicePrompt = false
    }

    /** «جرّب الصوت من غير نت» — بيولّد جملة قصيرة بـ Piper مباشرة (من غير سلسلة
     *  بدائل)، فلو فشل يظهر الخطأ الحقيقي بدل ما يبدّل بصمت لمزوّد تاني. (Build 65) */
    fun testOfflineVoice() {
        if (isTestingOfflineVoice) return
        if (!isOfflinePackReady()) {
            offlineVoiceTestResult = "الحزمة مش متحمّلة — حمّلها الأول من فوق."
            return
        }
        isTestingOfflineVoice = true
        offlineVoiceTestResult = null
        viewModelScope.launch(Dispatchers.IO) {
            try {
                val pcm = repo.offlinePack.speak("أهلاً، ده صوت من غير نت. لو سامعني كويس، الحزمة شغالة.")
                val wavFile = File(getApplication<Application>().cacheDir, "offline-voice-test.wav")
                wavFile.writeBytes(AudioUtils.pcmToWav(pcm, 24000))
                withContext(Dispatchers.Main) {
                    isTestingOfflineVoice = false
                    offlineVoiceTestResult = "✔ شغال — ده صوت ميرو (من غير نت — فصحى)"
                    playAudioFile(wavFile)
                }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                withContext(Dispatchers.Main) {
                    isTestingOfflineVoice = false
                    offlineVoiceTestResult = "الصوت من غير نت مش شغال: ${e.message ?: "خطأ غير معروف"}"
                }
            }
        }
    }

    fun refreshOfflinePackStatus() {
        offlinePackDownloaded = repo.offlinePack.isUsable()
        offlineNeedsUpgrade = repo.offlinePack.needsUpgrade()
        if (repo.offlinePack.isDownloaded()) offlineDownloadProgress = 1f
        // (Build 65: لو الحزمة القديمة موجودة والجديدة لسه، ابدأ تحديثها
        // تلقائي مرة واحدة في الجلسة — حوالي 240 ميجا تحميل مرة واحدة.)
        if (offlinePackEnabled && offlineNeedsUpgrade && !offlineDownloading && !offlineUpgradeAttemptedThisSession) {
            offlineUpgradeAttemptedThisSession = true
            downloadOfflinePack()
        }
    }

    fun saveOfflinePackEnabled(value: Boolean) {
        if (value == offlinePackEnabled) return
        offlinePackEnabled = value
        settings.offlinePackEnabled = value
        if (!value) {
            offlineDownloadJob?.cancel()
            offlineDownloading = false
            // لو الصوت اليدوي كان "من غير نت"، رجّعه تلقائي.
            if (voiceProvider == "offline") {
                voiceProvider = "auto"
                settings.voiceProvider = "auto"
            }
            settings.lastWorkingVoiceProvider = ""
        } else if (!repo.offlinePack.isDownloaded()) {
            downloadOfflinePack()
        } else {
            offlinePackDownloaded = true
            offlineNeedsUpgrade = false
            offlineDownloadProgress = 1f
        }
    }

    /** تحميل موديلات الحزمة مرة واحدة — بيتنده تلقائي لما التفعيل يتفتح،
     *  وبيكمّل من مكان ما وقف لو التحميل اتقطع. */
    fun downloadOfflinePack() {
        if (offlineDownloading) return
        if (repo.offlinePack.isDownloaded()) {
            offlinePackDownloaded = true
            offlineNeedsUpgrade = false
            offlineDownloadProgress = 1f
            offlineDownloadStatus = "الحزمة متحمّلة وجاهزة ✔"
            return
        }
        offlineDownloading = true
        offlineDownloadStatus = "بنحمّل الحزمة…"
        offlineDownloadJob = viewModelScope.launch(Dispatchers.IO) {
            try {
                // تحديث الواجهة كل 1% بس — التقدّم بييجي مع كل 64 كيلو.
                var lastShown = -1f
                repo.offlinePack.download { downloaded, total, _ ->
                    val p = if (total > 0) (downloaded.toFloat() / total.toFloat()).coerceIn(0f, 1f) else 0f
                    if (p - lastShown >= 0.01f || p >= 1f) {
                        lastShown = p
                        offlineDownloadProgress = p
                        val doneMb = downloaded / (1024 * 1024)
                        val totalMb = total / (1024 * 1024)
                        offlineDownloadStatus = "بنحمّل الحزمة… $doneMb من $totalMb ميجا"
                    }
                }
                withContext(Dispatchers.Main) {
                    offlineDownloading = false
                    offlinePackDownloaded = true
                    offlineNeedsUpgrade = false
                    offlineDownloadProgress = 1f
                    offlineDownloadStatus = "الحزمة اتحمّلت وجاهزة ✔"
                    // (Build 65: بعد أول تحميل ناجح، اقترح مرة واحدة اختيار
                    // صوت من غير نت — من غير ما نغيّر اختيار المستخدم لوحده.)
                    if (voiceProvider != "offline" && !settings.offlineVoicePromptShown) {
                        settings.offlineVoicePromptShown = true
                        showOfflineVoicePrompt = true
                    }
                }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                withContext(Dispatchers.Main) {
                    offlineDownloading = false
                    offlineDownloadStatus = e.message ?: "التحميل وقف — جرّب تاني."
                }
            }
        }
    }

    fun saveOcrReader(value: String) {
        ocrReader = value
        settings.ocrReader = value
    }

    /** المزود الفعّال للتفريغ: لو المختار مفتاحه اتمسح، يرجع تلقائي. */
    fun effectiveTranscriptionProvider(): String = when (transcriptionProvider) {
        "gemini" -> if (apiKey.isNotBlank() || apiKey2.isNotBlank()) "gemini" else "auto"
        "groq" -> if (groqApiKey.isNotBlank() || groqApiKey2.isNotBlank()) "groq" else "auto"
        "deepgram" -> if (deepgramApiKey.isNotBlank() || deepgramApiKey2.isNotBlank()) "deepgram" else "auto"
        else -> "auto"
    }

    /** المزود الفعّال للصوت: لو المختار مفتاحه اتمسح، يرجع تلقائي. */
    fun effectiveVoiceProvider(): String = when (voiceProvider) {
        "gemini" -> if (apiKey.isNotBlank() || apiKey2.isNotBlank()) "gemini" else "auto"
        "edge" -> "edge"
        // (Build 58: VoiceTuT من غير مفتاح — زي Edge.)
        "voicetut" -> "voicetut"
        "azure" -> if (azureApiKey.isNotBlank()) "azure" else "auto"
        "elevenlabs" -> if (elevenLabsApiKey.isNotBlank() || elevenLabsApiKey2.isNotBlank()) "elevenlabs" else "auto"
        "cartesia" -> if (cartesiaApiKey.isNotBlank() || cartesiaApiKey2.isNotBlank()) "cartesia" else "auto"
        // (Build 60: الصوت من غير نت — يدوي بس، ولازم الحزمة متحمّلة.)
        "offline" -> if (isOfflinePackReady()) "offline" else "auto"
        // (Build 52: صوت النظام متاح دائمًا — من غير مفتاح.)
        "system" -> "system"
        else -> "auto"
    }

    /** القارئ الفعّال للصور: لو المختار مفتاحه اتمسح، يرجع تلقائي. */
    fun effectiveOcrReader(): String = when (ocrReader) {
        "gemini" -> if (apiKey.isNotBlank()) "gemini" else "auto"
        "ocrspace" -> if (ocrSpaceApiKey.isNotBlank()) "ocrspace" else "auto"
        else -> "auto"
    }

    /** اسم مزود التفريغ النشط للعرض (الفعلي لو شغال، وإلا المختار). */
    fun transProviderLabel(): String =
        GeminiRepository.providerDisplayName(activeTransProvider.ifBlank { effectiveTranscriptionProvider() })

    /** اسم مزود الصوت النشط للعرض (الفعلي لو شغال، وإلا المختار). */
    fun voiceProviderLabel(): String =
        GeminiRepository.providerDisplayName(activeVoiceProvider.ifBlank { effectiveVoiceProvider() })

    fun saveGender(value: String) {
        if (value == gender) return
        gender = value
        settings.gender = value
        // (Build 59: تغيير النوع بيرجّع صوت VoiceTuT للافتراضي لو الصوت المحفوظ
        // مش من النوع الجديد — لو من نفس النوع يفضل زي ما هو.)
        val newVoiceTutSpeaker = VoiceTutTts.speakerAfterGenderChange(voiceTutSpeaker, value)
        if (newVoiceTutSpeaker != voiceTutSpeaker) {
            voiceTutSpeaker = newVoiceTutSpeaker
            settings.voiceTutSpeaker = newVoiceTutSpeaker
        }
        val fallback = defaultVoice()
        if (voiceName !in voiceListForGender()) {
            voiceName = fallback
            settings.voiceName = fallback
        }
        // (Build 46: تغيير الصوت بيلغي "آخر مزوّد شغال" — عشان التوليد الجاي يبدأ بـ Gemini الأول،
        // وهو المزوّد الوحيد اللي فيه الـ 30 صوت؛ غير كده الصوت المختار مبيتسمعش لو البديل هو اللي شغال.)
        settings.lastWorkingVoiceProvider = ""
        restartSpeechWithNewVoice()
    }

    fun saveLanguage(value: String) {
        language = value
        settings.language = value
    }

    fun saveStyle(value: String) {
        style = value
        settings.style = value
    }

    fun saveVoiceName(value: String) {
        if (value == voiceName) return
        voiceName = value
        settings.voiceName = value
        // (Build 48: الصوت والنوع مينفعش يختلفوا — القايمة فيها الـ 30 صوت مختلطين، فكان ممكن تختار "راجل"
        // وبعدها تختار صوت ست من القايمة (زي Sulafat) فيطلع الصوت ست. دلوقتي اختيار الصوت بيظبط النوع
        // تلقائي: صوت راجل معروف ← النوع "راجل"، صوت ست معروف ← النوع "ست"، فمزودات البديل كمان تختار الصح.)
        if (value in GeminiRepository.MALE_VOICES) {
            gender = "male"
            settings.gender = "male"
        } else if (value in GeminiRepository.FEMALE_VOICES) {
            gender = "female"
            settings.gender = "female"
        }
        // (Build 46: تغيير الصوت بيلغي "آخر مزوّد شغال" — عشان التوليد الجاي يبدأ بـ Gemini الأول،
        // وهو المزوّد الوحيد اللي فيه الـ 30 صوت؛ غير كده الصوت المختار مبيتسمعش لو البديل هو اللي شغال.)
        settings.lastWorkingVoiceProvider = ""
        restartSpeechWithNewVoice()
    }

    /** الاسم العربي لصوت VoiceTuT الفعّال (المختار أو افتراضي النوع) — للعرض في الواجهة. (Build 59) */
    fun voiceTutSpeakerLabel(): String =
        VoiceTutTts.arabicNameOfSpeaker(VoiceTutTts.resolveSpeaker(voiceTutSpeaker, gender))

    /** (Build 59: اختيار صوت VoiceTuT بيظبط النوع تلقائي — زي Build 48 للصوت العادي:
     *  صوت راجل معروف ← النوع "راجل"، صوت ست معروفة ← النوع "ست".) */
    fun saveVoiceTutSpeaker(value: String) {
        if (value == voiceTutSpeaker) return
        voiceTutSpeaker = value
        settings.voiceTutSpeaker = value
        val g = VoiceTutTts.genderOfSpeaker(value)
        if (g != null && g != gender) {
            gender = g
            settings.gender = g
        }
        settings.lastWorkingVoiceProvider = ""
        restartSpeechWithNewVoice()
    }

    /** مهمة إعادة التوليد بعد تغيير الصوت — بتتلغي لو الصوت اتغيّر تاني قبل ما تبدأ. */
    private var voiceRestartJob: Job? = null

    /** لو توليد صوت شغال وغيّر الصوت (أو النوع)، يوقف التوليد الحالي ويبدأه من الأول بالصوت الجديد — النص زي ما هو، من غير إعادة إدخال أو استخراج الملف. البودكاست مستثنى (أصواته ثابتة: مضيف وضيف). */
    private fun restartSpeechWithNewVoice() {
        if (style == "podcast") return
        if (!isSpeaking) return
        cancelCurrentJob()
        voiceRestartJob?.cancel()
        voiceRestartJob = viewModelScope.launch {
            // استنى لحد ما السيرفس يوقف فعلاً قبل ما نبدأ من جديد (بحد أقصى ~10 ثواني).
            var waited = 0
            while ((TranscriptionStore.state.value.running || SpeechStore.state.value.running) && waited < 100) {
                delay(100)
                waited++
            }
            speak()
        }
    }

    fun defaultVoice(): String = if (gender == "male") "Charon" else "Kore"

    fun voiceListForGender(): List<String> =
        if (gender == "male") GeminiRepository.MALE_VOICES else GeminiRepository.FEMALE_VOICES

    fun languageCode(): String = if (language == "egyptian") "ar-EG" else "ar-001"

    fun voiceLabel(): String {
        val g = if (gender == "male") "راجل" else "ست"
        val l = if (language == "egyptian") "مصري" else "فصحى"
        val s = when (style) {
            "poetry" -> "إلقاء شعر"
            "story" -> "سرد قصص"
            "podcast" -> "بودكاست (صوتين)"
            else -> "قراءة عادية"
        }
        return "صوت $g — $l — $s (صوت: ${actualVoiceName()})"
    }

    fun testKey() {
        viewModelScope.launch {
            isTestingKey = true
            keyTest = null
            val ok = withContext(Dispatchers.IO) { repo.testKey(apiKey.trim()) }
            keyTest = if (ok) "المفتاح شغال ✔" else "المفتاح مش شغال — اتأكد من نسخه صح وحاول تاني"
            isTestingKey = false
        }
    }

    fun testGroqKey() {
        viewModelScope.launch {
            isTestingGroqKey = true
            groqKeyTest = null
            val result = withContext(Dispatchers.IO) { repo.testGroqKey(groqApiKey.trim()) }
            groqKeyTest = result.fold(
                onSuccess = { "المفتاح شغال ✔" },
                onFailure = { "المفتاح مش شغال: ${it.message ?: "خطأ غير معروف"}" }
            )
            isTestingGroqKey = false
        }
    }

    fun testAzureKey() {
        viewModelScope.launch {
            isTestingAzureKey = true
            azureKeyTest = null
            val result = withContext(Dispatchers.IO) { repo.testAzureKey(azureApiKey.trim(), azureRegion.trim()) }
            azureKeyTest = result.fold(
                onSuccess = { "المفتاح شغال ✔" },
                onFailure = { "المفتاح مش شغال: ${it.message ?: "خطأ غير معروف"}" }
            )
            isTestingAzureKey = false
        }
    }

    fun testDeepgramKey() {
        viewModelScope.launch {
            isTestingDeepgramKey = true
            deepgramKeyTest = null
            val result = withContext(Dispatchers.IO) { repo.testDeepgramKey(deepgramApiKey.trim()) }
            deepgramKeyTest = result.fold(
                onSuccess = { "المفتاح شغال ✔" },
                onFailure = { "المفتاح مش شغال: ${it.message ?: "خطأ غير معروف"}" }
            )
            isTestingDeepgramKey = false
        }
    }

    fun testElevenLabsKey() {
        viewModelScope.launch {
            isTestingElevenLabsKey = true
            elevenLabsKeyTest = null
            val result = withContext(Dispatchers.IO) { repo.testElevenLabsKey(elevenLabsApiKey.trim()) }
            elevenLabsKeyTest = result.fold(
                onSuccess = { "المفتاح شغال ✔" },
                onFailure = { "المفتاح مش شغال: ${it.message ?: "خطأ غير معروف"}" }
            )
            isTestingElevenLabsKey = false
        }
    }

    fun testCartesiaKey() {
        viewModelScope.launch {
            isTestingCartesiaKey = true
            cartesiaKeyTest = null
            val result = withContext(Dispatchers.IO) { repo.testCartesiaKey(cartesiaApiKey.trim()) }
            cartesiaKeyTest = result.fold(
                onSuccess = { "المفتاح شغال ✔" },
                onFailure = { "المفتاح مش شغال: ${it.message ?: "خطأ غير معروف"}" }
            )
            isTestingCartesiaKey = false
        }
    }

    fun testOcrSpaceKey() {
        viewModelScope.launch {
            isTestingOcrSpaceKey = true
            ocrSpaceKeyTest = null
            val result = withContext(Dispatchers.IO) { repo.testOcrSpaceKey(ocrSpaceApiKey.trim()) }
            ocrSpaceKeyTest = result.fold(
                onSuccess = { "المفتاح شغال ✔" },
                onFailure = { "المفتاح مش شغال: ${it.message ?: "خطأ غير معروف"}" }
            )
            isTestingOcrSpaceKey = false
        }
    }

    // ---------- اختبار المفتاح التاني + OpenRouter (Build 56) ----------
    fun testKey2() {
        viewModelScope.launch {
            isTestingKey2 = true
            key2Test = null
            val ok = withContext(Dispatchers.IO) { repo.testKey(apiKey2.trim()) }
            key2Test = if (ok) "المفتاح شغال ✔" else "المفتاح مش شغال — اتأكد من نسخه صح وحاول تاني"
            isTestingKey2 = false
        }
    }

    fun testGroqKey2() {
        viewModelScope.launch {
            isTestingGroqKey2 = true
            groqKey2Test = null
            val result = withContext(Dispatchers.IO) { repo.testGroqKey(groqApiKey2.trim()) }
            groqKey2Test = result.fold(
                onSuccess = { "المفتاح شغال ✔" },
                onFailure = { "المفتاح مش شغال: ${it.message ?: "خطأ غير معروف"}" }
            )
            isTestingGroqKey2 = false
        }
    }

    fun testDeepgramKey2() {
        viewModelScope.launch {
            isTestingDeepgramKey2 = true
            deepgramKey2Test = null
            val result = withContext(Dispatchers.IO) { repo.testDeepgramKey(deepgramApiKey2.trim()) }
            deepgramKey2Test = result.fold(
                onSuccess = { "المفتاح شغال ✔" },
                onFailure = { "المفتاح مش شغال: ${it.message ?: "خطأ غير معروف"}" }
            )
            isTestingDeepgramKey2 = false
        }
    }

    fun testElevenLabsKey2() {
        viewModelScope.launch {
            isTestingElevenLabsKey2 = true
            elevenLabsKey2Test = null
            val result = withContext(Dispatchers.IO) { repo.testElevenLabsKey(elevenLabsApiKey2.trim()) }
            elevenLabsKey2Test = result.fold(
                onSuccess = { "المفتاح شغال ✔" },
                onFailure = { "المفتاح مش شغال: ${it.message ?: "خطأ غير معروف"}" }
            )
            isTestingElevenLabsKey2 = false
        }
    }

    fun testCartesiaKey2() {
        viewModelScope.launch {
            isTestingCartesiaKey2 = true
            cartesiaKey2Test = null
            val result = withContext(Dispatchers.IO) { repo.testCartesiaKey(cartesiaApiKey2.trim()) }
            cartesiaKey2Test = result.fold(
                onSuccess = { "المفتاح شغال ✔" },
                onFailure = { "المفتاح مش شغال: ${it.message ?: "خطأ غير معروف"}" }
            )
            isTestingCartesiaKey2 = false
        }
    }

    fun testOpenRouterKey() {
        viewModelScope.launch {
            isTestingOpenRouterKey = true
            openRouterKeyTest = null
            val result = withContext(Dispatchers.IO) { repo.testOpenRouterKey(openRouterApiKey.trim()) }
            openRouterKeyTest = result.fold(
                onSuccess = { "المفتاح شغال ✔" },
                onFailure = { "المفتاح مش شغال: ${it.message ?: "خطأ غير معروف"}" }
            )
            isTestingOpenRouterKey = false
        }
    }

    // ---------- التفريغ ----------
    var transFileName by mutableStateOf("")
        private set
    var transStatus by mutableStateOf("")
        private set
    var isTranscribing by mutableStateOf(false)
        private set
    var transResult by mutableStateOf("")
        private set
    /** (Build 66: محرك التفريغ من غير نت اللي اشتغل فعلاً — "fastconformer" أو "whisper".) */
    var transOfflineEngine by mutableStateOf("")
        private set
    /** (Build 66: تنبيه لو FastConformer وقع وكمّلنا بـ Whisper الاحتياطي.) */
    var transOfflineFallbackNotice by mutableStateOf<String?>(null)
        private set
    /** (Build 67: تشخيص فلتر الكلام من غير نت — عدد المقاطع ومدة الكلام،
     *  ولو الفلتر مالقاش كلام وفرّغنا بنوافذ ثابتة.) */
    var transOfflineVadSegments by mutableStateOf(0)
        private set
    var transOfflineVadSpeechSeconds by mutableStateOf(0f)
        private set
    var transOfflineVadEmptyFallback by mutableStateOf(false)
        private set
    /** (Build 68: باقي تشخيص التفريغ من غير نت — مستوى الصوت ومدة الملف
     *  وعدد النوافذ اللي اتبعتت للموديل — بيتبيّن حتى لما التفريغ يفشل.) */
    var transOfflineAudioRms by mutableStateOf(0f)
        private set
    var transOfflineDurationSeconds by mutableStateOf(0f)
        private set
    var transOfflineWindowsTried by mutableStateOf(0)
        private set
    var sharedText by mutableStateOf("")
        private set
    var transSegmentCurrent by mutableStateOf(0)
        private set
    var transSegmentTotal by mutableStateOf(0)
        private set
    /** آخر ملف تفريغ (للإعادة بنفس الملف من غير ما تختاره تاني). */
    private var lastTransFile: File? = null
    private var lastTransMime: String = ""
    /** مهمة جلب الكابشن من لينك يوتيوب (عشان زرار الإيقاف يلغيها). */
    private var linkJob: Job? = null
    /** مهمة مراقبة حالة توليد الصوت — بتنسخ حالة المتجر للشاشة كل ثانية أثناء التوليد،
     * عشان الشاشة توري التقدم حتى لو المتابعة اللي في الـ init وقفت لأي سبب. */
    private var speechWatchJob: Job? = null
    /** اتعمل توليد صوت قبل كده في الجلسة دي (لزر "إعادة التوليد"). */
    var hasGeneratedSpeech by mutableStateOf(false)
        private set
    /** التفريغ الحالي محفوظ في التطبيق (هيظهر تاني بعد قفل التطبيق وفتحه). */
    var isTranscriptionSaved by mutableStateOf(settings.isTranscriptionSaved)
        private set
    /** الصوت الحالي محفوظ في التطبيق (هيظهر تاني بعد قفل التطبيق وفتحه). */
    var isAudioSaved by mutableStateOf(settings.isAudioSaved)
        private set

    init {
        // (Build 65: حالة النت عند الفتح — للّافتة «مفيش نت» في الشاشات.)
        refreshConnectivity()
        // (Build 65: لو الحزمة القديمة موجودة والجديدة لسه، ابدأ تحديثها
        // تلقائي مرة واحدة في الجلسة — شوف refreshOfflinePackStatus.)
        refreshOfflinePackStatus()
        // اختيار المزوّد اليدوي بيرجع "تلقائي" مع كل فتحة للتطبيق (طلب ميمو):
        // لو اختار مزوّد معيّن وقفل البرنامج، لما يرجع يلاقيه تلقائي مش ثابت على اختياره.
        if (transcriptionProvider != "auto" || voiceProvider != "auto" || ocrReader != "auto") {
            transcriptionProvider = "auto"
            voiceProvider = "auto"
            ocrReader = "auto"
            settings.transcriptionProvider = "auto"
            settings.voiceProvider = "auto"
            settings.ocrReader = "auto"
        }
        // لو تفريغ خلص والتطبيق اتقفل واتفتح تاني، اعرض آخر نتيجة محفوظة.
        viewModelScope.launch(Dispatchers.IO) {
            try {
                val last = TranscriptionStore.loadLastResult(getApplication())
                if (last != null && !TranscriptionStore.state.value.running && settings.isTranscriptionSaved) {
                    withContext(Dispatchers.Main) {
                        transResult = last
                        sharedText = last
                        transStatus = "خلص التفريغ ✔"
                    }
                }
            } catch (e: Exception) {
                if (e is CancellationException) throw e
                // أي خطأ في تحميل آخر نتيجة ميقتلش التطبيق عند الفتح
            }
        }
        // تابع حالة التفريغ اللي شغال في الخلفية (تقدم/نتيجة/خطأ) — الشاشة
        // توري التقدم الحالي بدل ما تبدأ من جديد لما المستخدم يرجع.
        viewModelScope.launch {
            try {
                TranscriptionStore.state.collect { state ->
                isTranscribing = state.running
                isTranscriptionSaved = settings.isTranscriptionSaved
                if (state.fileName.isNotBlank()) transFileName = state.fileName
                if (state.status.isNotBlank()) transStatus = state.status
                transSegmentCurrent = state.currentSegment
                transSegmentTotal = state.totalSegments
                if (state.provider.isNotBlank()) activeTransProvider = state.provider
                // (Build 66: محرك التفريغ من غير نت اللي اشتغل فعلاً + تنبيه التبديل.)
                if (state.offlineEngine.isNotBlank()) transOfflineEngine = state.offlineEngine
                transOfflineFallbackNotice = state.offlineFallbackNotice
                // (Build 67: تشخيص فلتر الكلام من غير نت.)
                transOfflineVadSegments = state.offlineVadSegments
                transOfflineVadSpeechSeconds = state.offlineVadSpeechSeconds
                transOfflineVadEmptyFallback = state.offlineVadEmptyFallback
                // (Build 68: باقي التشخيص — مستوى الصوت ومدة الملف وعدد النوافذ.)
                transOfflineAudioRms = state.offlineAudioRms
                transOfflineDurationSeconds = state.offlineDurationSeconds
                transOfflineWindowsTried = state.offlineWindowsTried
                if (state.result.isNotBlank()) {
                    transResult = state.result
                    sharedText = state.result
                }
                }
            } catch (e: Exception) {
                if (e is CancellationException) throw e
            }
        }
        // لو صوت اتولد والتطبيق اتقفل واتفتح تاني، اعرض آخر ملفات الصوت المحفوظة
        // (صوت عادي وبودكاست — خانة لكل نوع). (Build 55)
        viewModelScope.launch(Dispatchers.IO) {
            try {
                val voice = SpeechStore.loadAudio(getApplication(), "voice")
                val podcast = SpeechStore.loadAudio(getApplication(), "podcast")
                if ((voice != null || podcast != null) && !SpeechStore.state.value.running && settings.isAudioSaved) {
                    // (Build 46: النص المحفوظ مع الصوت بيرجع معاه في خانة النص.)
                    val savedText = try { savedSpeechTextFile.readText().trim() } catch (e: Exception) { "" }
                    withContext(Dispatchers.Main) {
                        voiceAudioFile = voice
                        podcastAudioFile = podcast
                        audioFile = SpeechStore.loadLastAudio(getApplication())
                        speakStatus = "الصوت جاهز ✔ — اضغط تشغيل"
                        if (savedText.isNotBlank()) onSpeakTextChanged(TextFieldValue(savedText))
                    }
                }
            } catch (e: Exception) {
                if (e is CancellationException) throw e
                // أي خطأ في تحميل آخر صوت ميقتلش التطبيق عند الفتح
            }
        }
        // تابع حالة توليد الصوت اللي شغال في الخلفية — الشاشة توري التقدم
        // الحالي بدل ما تبدأ من جديد لما المستخدم يرجع.
        viewModelScope.launch {
            try {
                SpeechStore.state.collect { state ->
                isSpeaking = state.running
                isAudioSaved = settings.isAudioSaved
                if (state.status.isNotBlank()) speakStatus = state.status
                speakPhase = state.phase
                speakChunkCurrent = state.currentChunk
                speakChunkTotal = state.totalChunks
                if (state.provider.isNotBlank()) activeVoiceProvider = state.provider
                // (Build 65: لما توليد يخلص والصوت طلع من مزوّد غير المتوقع،
                // بيّن ده بوضوح بدل اللافتة الصغيرة.)
                if (wasSpeaking && !state.running && state.provider.isNotBlank()) {
                    voiceFallbackNotice = fallbackNoticeFor(state.provider)
                }
                wasSpeaking = state.running
                if (state.audioPath.isNotBlank()) {
                    onNewAudioFile(File(state.audioPath), state.kind)
                }
                hasSpeechPartial = state.hasPartial
                speechPartialCompleted = state.partialCompleted
                speechPartialTotal = state.partialTotal
                }
            } catch (e: Exception) {
                if (e is CancellationException) throw e
            }
        }
        // (Build 52: الاستكمال — لو توليد صوت وقف في النص والتطبيق اتقفل،
        // اعرض زرار «كمّل» لما يرجع يفتح.)
        viewModelScope.launch(Dispatchers.IO) {
            try {
                val partial = repo.loadSpeechPartial()
                if (partial != null) {
                    withContext(Dispatchers.Main) {
                        hasSpeechPartial = true
                        speechPartialCompleted = partial.completed
                        speechPartialTotal = partial.total
                    }
                }
            } catch (e: Exception) {
                if (e is CancellationException) throw e
            }
        }
    }

    fun transcribe(file: File, mimeType: String) {
        lastTransFile = file
        lastTransMime = mimeType
        transFileName = file.name
        transResult = ""
        transStatus = "بنبدأ…"
        transSegmentCurrent = 0
        transSegmentTotal = 0
        activeTransProvider = ""
        // (Build 66: مسح محرك وتنبيه المهمة اللي فاتت.)
        transOfflineEngine = ""
        transOfflineFallbackNotice = null
        // (Build 67: مسح تشخيص الفلتر بتاع المهمة اللي فاتت.)
        transOfflineVadSegments = 0
        transOfflineVadSpeechSeconds = 0f
        transOfflineVadEmptyFallback = false
        // (Build 68: مسح باقي التشخيص.)
        transOfflineAudioRms = 0f
        transOfflineDurationSeconds = 0f
        transOfflineWindowsTried = 0
        isTranscribing = true
        // التفريغ بيشتغل في فورجراوند سيرفس عشان يكمّل في الخلفية.
        // لو السيرفس مقدرش يبدأ، نرجّع الحالة بدل ما الشاشة تفضل تلف على الفاضي.
        try {
            TranscriptionService.start(getApplication(), file, mimeType)
        } catch (e: Exception) {
            isTranscribing = false
            transStatus = "مش قادر أشغّل التفريغ — جرّب تاني"
        }
    }

    /** هل فيه ملف جاهز لإعادة التفريغ (نفس الملف من غير ما تختاره تاني). */
    fun canRetryTranscription(): Boolean = lastTransFile != null && !isTranscribing

    /** يعيد تفريغ آخر ملف من الأول (ريفرش للتفريغ). */
    fun retryTranscription() {
        val file = lastTransFile ?: return
        if (isTranscribing) return
        transcribe(file, lastTransMime)
    }

    /**
     * يجيب نص فيديو يوتيوب من اللينك من غير تحميل الفيديو: الأول من الكابشن،
     * ولو الفيديو مفيهوش كابشن، Gemini بيسمع الفيديو نفسه من اللينك (Build 49 — لازم مفتاح Gemini والفيديو يكون عام).
     * النتيجة بتتحط في نفس مكان نتيجة التفريغ، فزرار "ابعته للنطق" بيشتغل عليها عادي.
     */
    fun transcribeFromLink(url: String) {
        if (isTranscribing) return
        val videoId = YouTubeCaptions.extractVideoId(url)
        if (videoId == null) {
            transStatus = "اللينك مش صحيح — حط لينك فيديو يوتيوب"
            return
        }
        linkJob?.cancel()
        transFileName = "فيديو يوتيوب"
        transResult = ""
        transStatus = "بنجيب النص من اللينك…"
        transSegmentCurrent = 0
        transSegmentTotal = 0
        activeTransProvider = ""
        // (Build 66: مسح محرك وتنبيه المهمة اللي فاتت.)
        transOfflineEngine = ""
        transOfflineFallbackNotice = null
        // (Build 67: مسح تشخيص الفلتر بتاع المهمة اللي فاتت.)
        transOfflineVadSegments = 0
        transOfflineVadSpeechSeconds = 0f
        transOfflineVadEmptyFallback = false
        // (Build 68: مسح باقي التشخيص.)
        transOfflineAudioRms = 0f
        transOfflineDurationSeconds = 0f
        transOfflineWindowsTried = 0
        isTranscribing = true
        linkJob = viewModelScope.launch(Dispatchers.IO) {
            try {
                var fromListening = false
                val text = try {
                    YouTubeCaptions.fetchCaptions(videoId)
                } catch (e: YouTubeCaptions.NoCaptionsException) {
                    // (Build 49: الفيديو مفيهوش كابشن — Gemini يسمع الفيديو نفسه من اللينك، من غير تحميل ومن غير كابشن.)
                    if (apiKey.isBlank() && apiKey2.isBlank()) throw e
                    withContext(Dispatchers.Main) {
                        transStatus = "الفيديو ده مفيهوش كابشن — هسمعه بـ Gemini…"
                    }
                    fromListening = true
                    repo.transcribeYouTubeByListening("https://www.youtube.com/watch?v=$videoId", apiKey.trim(), apiKey2.trim())
                }
                TranscriptionStore.saveResult(getApplication(), text)
                withContext(Dispatchers.Main) {
                    // (Build 53: نتيجة فاضية تتعرض "مفيش كلام واضح" بدل نص فاضي.)
                    val displayText = text.ifBlank { "مفيش كلام واضح" }
                    transResult = displayText
                    sharedText = displayText
                    transStatus = if (fromListening) "خلص التفريغ ✔ (من الاستماع للفيديو)" else "خلص التفريغ ✔ (من كابشن الفيديو)"
                    isTranscribing = false
                    // نص جديد غير محفوظ — الحفظ القديم كان للنص اللي قبله.
                    isTranscriptionSaved = false
                    settings.isTranscriptionSaved = false
                }
            } catch (e: Exception) {
                if (e is CancellationException) throw e
                withContext(Dispatchers.Main + NonCancellable) {
                    isTranscribing = false
                    transStatus = if (e is YouTubeCaptions.NoCaptionsException) {
                        "الفيديو ده مفيهوش كابشن — جرّب فيديو تاني، أو نزّل الفيديو وفرّغه من الملف"
                    } else {
                        "مش قادر أجيب النص من اللينك دلوقتي — اتأكد من النت واللينك وجرّب تاني"
                    }
                }
            }
            // ملاحظة: بنسيب مرجع المهمة زي ما هو بعد ما تخلص — كل الفحوصات
            // بتستخدم isActive، فمهمة خلصانة مش هتتلغي ولا هتوقف حاجة.
        }
    }

    /** يوقف المهمة الشغالة (تفريغ أو توليد صوت أو استخراج نص) — بيبعت أمر إلغاء للسيرفس، أو يلغي مهمة الاستخراج.
     *  (Build 53: إلغاء مراقب الصوت هنا اتشال — كان بيقتل الحلقة اللي بتنسخ حالة
     *  السيرفس للشاشة كل ثانية، فبعد الإيقاف اليدوي hasPartial=true ماكانتش
     *  بتوصل أبدًا وزرار «كمّل» ماكانش بيظهر. المراقب بيقف لوحده لما المهمة تخلص.) */
    fun cancelCurrentJob() {
        if (isExtracting) {
            cancelExtraction()
        } else if (linkJob?.isActive == true) {
            // جلب الكابشن من اللينك شغال في الـ ViewModel مش في السيرفس — إلغاؤه مباشر.
            linkJob?.cancel()
            linkJob = null
            isTranscribing = false
            transStatus = "اتلغى التفريغ"
        } else {
            // الزرار يرد على الشاشة فورًا (يوقف اللف ويكتب "اتلغى") حتى لو أمر الإلغاء
            // للسيرفس اتأخر أو موصلش — قبل كده الشاشة كانت بتفضل تلف كأن الزرار مش شغال.
            if (isSpeaking) {
                isSpeaking = false
                speakStatus = "اتلغى توليد الصوت"
            }
            if (isTranscribing) {
                isTranscribing = false
                transStatus = "اتلغى التفريغ"
            }
            TranscriptionService.cancel(getApplication())
        }
    }

    fun setStatusMessage(message: String) {
        transStatus = message
    }

    fun setSpeakStatusMessage(message: String) {
        speakStatus = message
    }

    /** يحفظ التفريغ الحالي داخل التطبيق (مش داونلود) — أو يلغي حفظه لو محفوظ. */
    fun toggleSaveTranscription() {
        if (transResult.isBlank()) return
        isTranscriptionSaved = !isTranscriptionSaved
        settings.isTranscriptionSaved = isTranscriptionSaved
        transStatus = if (isTranscriptionSaved) "اتحفظ ✔ — هيفضل موجود لما تفتح التطبيق تاني"
            else "اتلغى الحفظ — مش هيظهر لما تفتح التطبيق تاني"
    }

    /** يمسح نتيجة التفريغ المحفوظة من التطبيق — بعد تأكيد المستخدم. (Build 57) */
    fun deleteSavedTranscription() {
        TranscriptionStore.deleteSavedResult(getApplication())
        TranscriptionStore.update { it.copy(result = "") }
        settings.isTranscriptionSaved = false
        isTranscriptionSaved = false
        transResult = ""
        sharedText = ""
        transStatus = "اتمسح المحفوظ ✔"
    }

    /** ملف النص المحفوظ مع الصوت (بيتكتب لما يتداس "حفظ في التطبيق" في شاشة النطق). */
    private val savedSpeechTextFile get() = File(getApplication<Application>().cacheDir, "saved-speech-text.txt")

    /** يحفظ الصوت الحالي داخل التطبيق (مش داونلود) — أو يلغي حفظه لو محفوظ. */
    fun toggleSaveAudio() {
        if (audioFile == null) return
        isAudioSaved = !isAudioSaved
        settings.isAudioSaved = isAudioSaved
        // (Build 46: الحفظ بيحفظ النص كمان مش الصوت بس — بيتكتب في ملف جنب الصوت،
        // وبيترجع معاه لما التطبيق يتفتح تاني.)
        if (isAudioSaved) {
            val textToSave = speakText.text.trim()
            viewModelScope.launch(Dispatchers.IO) {
                try {
                    if (textToSave.isNotBlank()) savedSpeechTextFile.writeText(textToSave)
                    else savedSpeechTextFile.delete()
                } catch (e: Exception) { /* فشل حفظ النص ميمنعش حفظ الصوت */ }
            }
            speakStatus = "اتحفظ ✔ — الصوت والنص هيفضلوا موجودين لما تفتح التطبيق تاني"
        } else {
            viewModelScope.launch(Dispatchers.IO) {
                try { savedSpeechTextFile.delete() } catch (e: Exception) { }
            }
            speakStatus = "اتلغى الحفظ — مش هيظهر لما تفتح التطبيق تاني"
        }
    }

    /** يمسح صوت محفوظ (عادي أو بودكاست) من التطبيق — بعد تأكيد المستخدم.
     *  لو الصوت ده هو اللي شغال أو المحمّل دلوقتي، التشغيل بيقف الأول.
     *  النص المحفوظ مع الصوت بيتمسح بس لما الخانتين يفضوا. (Build 57) */
    fun deleteSavedAudio(kind: String) {
        val file = if (kind == "podcast") podcastAudioFile else voiceAudioFile
        if (file == null) return
        if (playingFile == file || audioFile == file) {
            stopAudio()
            audioFile = null
        }
        val otherExists = if (kind == "podcast") voiceAudioFile != null else podcastAudioFile != null
        SpeechStore.deleteAudio(getApplication(), kind)
        if (kind == "podcast") podcastAudioFile = null else voiceAudioFile = null
        val effects = audioDeleteEffects(kind, otherExists)
        if (effects.clearSavedFlag) {
            isAudioSaved = false
            settings.isAudioSaved = false
            viewModelScope.launch(Dispatchers.IO) {
                try { savedSpeechTextFile.delete() } catch (e: Exception) { }
            }
        }
        speakStatus = "اتمسح المحفوظ ✔"
    }

    fun useTranscriptionAsSpeakText() {
        if (transResult.isNotBlank()) {
            onSpeakTextChanged(TextFieldValue(transResult))
            clearLoadedFile()
        }
    }

    // ---------- الملف المحمّل في شاشة النطق (لزر "تغيير الملف") ----------
    /** اسم آخر ملف حُمّل في شاشة النطق (null لو النص مكتوب يدوي أو من التفريغ). */
    var loadedFileName by mutableStateOf<String?>(null)
        private set
    /** مصدر الملف المحمّل: "file" أو "image" أو "camera". */
    var loadedFileSource by mutableStateOf<String?>(null)
        private set

    fun markLoadedFile(name: String, source: String) {
        loadedFileName = name
        loadedFileSource = source
    }

    fun clearLoadedFile() {
        loadedFileName = null
        loadedFileSource = null
    }

    // ---------- النطق ----------
    /** نص شاشة النطق مع مكان المؤشر/التحديد — عشان "اقرأ من أي حتة" (Build 53):
     *  التحديد والمؤشر بيتتبعوا هنا مش في الشاشة بس. */
    var speakText by mutableStateOf(TextFieldValue(""))
    /** نص مؤكد لقطه لحظة ما المستخدم حدد جزء أو حط المؤشر — التوليد بيقرأ منه
     *  حتى لو التحديد اتلغى بعد كده (بعض الكيبوردات بتصفّر التحديد عند إغلاقها،
     *  فالتوليد كان بيرجع للنص كله رغم إن التلميح كان صح). (Build 55) */
    var pendingSpeakText by mutableStateOf<String?>(null)
        private set

    /** النص الفعلي لقيمة خانة معينة — نفس قواعد effectiveSpeakText بس على قيمة
     *  متبعتة مش على الحالة الحية. (منطق نقي بيتختبر لوحده.) */
    private fun effectiveTextOf(value: TextFieldValue): String {
        val full = value.text
        val sel = value.selection
        val start = minOf(sel.start, sel.end).coerceIn(0, full.length)
        val end = maxOf(sel.start, sel.end).coerceIn(0, full.length)
        return when {
            start != end -> full.substring(start, end)
            start > 0 && start < full.length -> full.substring(start)
            else -> full
        }
    }

    /** فيه تحديد أو مؤشر نشط في قيمة خانة معينة. (منطق نقي بيتختبر لوحده.) */
    private fun hasSelectionIn(value: TextFieldValue): Boolean {
        val full = value.text
        val sel = value.selection
        val start = minOf(sel.start, sel.end)
        val end = maxOf(sel.start, sel.end)
        return (start != end) || (start > 0 && start < full.length)
    }

    /** نقطة الدخول الوحيدة لتغيير نص خانة النطق — من الكتابة أو أي تحميل برمجي.
     *  لو النص اتغير، اللقطة بتتحسب من القيمة الجديدة (تحديد نشط → لقطة جديدة،
     *  غير كده → بتتمسح)؛ لو التحديد بس هو اللي اتغير، التحديد النشط بيعمل لقطة
     *  جديدة، أما انهيار التحديد لـ 0 أو لآخر النص فبيحافظ على اللقطة القديمة —
     *  ده اللي بيحصل لما الكيبورد يتقفل بعد ما المستخدم يحط المؤشر. (Build 55) */
    fun onSpeakTextChanged(value: TextFieldValue) {
        val textChanged = value.text != speakText.text
        speakText = value
        pendingSpeakText = when {
            textChanged -> if (hasSelectionIn(value)) effectiveTextOf(value).trim().takeIf { it.isNotBlank() } else null
            hasSelectionIn(value) -> effectiveTextOf(value).trim().takeIf { it.isNotBlank() }
            else -> pendingSpeakText
        }
    }

    /** حجم مقطع الصوت (من الإعدادات) — بيتبعت للسيرفس مع كل توليد. (Build 53) */
    var ttsChunkChars by mutableStateOf(settings.ttsChunkChars)
        private set

    fun saveTtsChunkChars(value: Int) {
        ttsChunkChars = value
        settings.ttsChunkChars = value
    }

    /** النص الفعلي اللي هيتولد صوته: لو المستخدم محدد جزء بإصبعه يتقرأ الجزء ده بس،
     *  ولو حاطط المؤشر في نص النص يتقرأ من المؤشر لآخر النص، غير كده النص كله.
     *  (المؤشر في آخر النص بالظبط بيتعامل زي "النص كله" — ده الوضع الافتراضي
     *  بعد تحميل ملف، فمينفعش يطلع فاضي.) */
    fun effectiveSpeakText(): String = effectiveTextOf(speakText)

    /** فيه تحديد أو مؤشر نشط في خانة النص — لرسالة التلميح تحت الخانة. */
    fun hasSpeakSelection(): Boolean = hasSelectionIn(speakText)

    /** أول 40 حرف من النص اللي هيتولد صوته فعلًا — للتلميح تحت الخانة،
     *  عشان المستخدم يشوف بعينه المؤشر اتلقط ولا لأ. (Build 55: اللقطة أولاً.) */
    fun speakPreview(): String {
        val snap = pendingSpeakText?.trim()
        if (!snap.isNullOrBlank()) return snap.take(40) + "…"
        if (!hasSpeakSelection()) return ""
        return effectiveSpeakText().trim().take(40) + "…"
    }
    var speakStatus by mutableStateOf("")
        private set
    var isSpeaking by mutableStateOf(false)
        private set
    /** مرحلة توليد الصوت في الخلفية: "script" أو "audio" — للعرض في الشاشة. */
    var speakPhase by mutableStateOf("")
        private set
    /** المقطع الحالي من إجمالي مقاطع الصوت — للعرض في الشاشة. */
    var speakChunkCurrent by mutableStateOf(0)
        private set
    var speakChunkTotal by mutableStateOf(0)
        private set
    /** فيه توليد صوت ناقص محفوظ (وقف في النص) — لزرار «كمّل». (Build 52) */
    var hasSpeechPartial by mutableStateOf(false)
        private set
    var speechPartialCompleted by mutableStateOf(0)
        private set
    var speechPartialTotal by mutableStateOf(0)
        private set
    var audioFile by mutableStateOf<File?>(null)
        private set
    /** الصوت العادي والبودكاست — خانة لكل نوع عشان توليد واحد ميمسحش التاني. (Build 55) */
    var voiceAudioFile by mutableStateOf<File?>(null)
        private set
    var podcastAudioFile by mutableStateOf<File?>(null)
        private set

    /** يوجّه صوت جديد لخانته حسب نوعه ("voice"/"podcast") ويخليه الصوت الحالي. (Build 55) */
    private fun onNewAudioFile(file: File, kind: String) {
        audioFile = file
        if (kind == "podcast") podcastAudioFile = file else voiceAudioFile = file
    }
    var isPlaying by mutableStateOf(false)
        private set
    /** التشغيل متوقف مؤقتًا — «تشغيل» بعدها يكمّل من نفس المكان مش من الأول. (Build 54) */
    var isPaused by mutableStateOf(false)
        private set
    /** موضع التشغيل الحالي ومدة الصوت — لشريط التقديم. (Build 54) */
    var playPositionMs by mutableStateOf(0)
        private set
    var playDurationMs by mutableStateOf(0)
        private set
    /** المستخدم بيجرّ شريط التقديم دلوقتي — المراقب ميكتبش فوق إصبعه. (Build 54) */
    var isSeekingAudio by mutableStateOf(false)
        private set

    private var player: MediaPlayer? = null
    /** موضع الإيقاف المؤقت — «تشغيل» ترجع من هنا. (Build 54) */
    private var pausedPositionMs = 0
    /** الملف المحمّل في المشغّل حاليًا (الصوت الكامل أو الجزء المحفوظ). (Build 54) */
    private var playingFile: File? = null
    private var positionPollJob: Job? = null

    fun speak() = startSpeech(resume = false)

    /** يكمّل توليد صوت وقف في النص — من المقاطع المحفوظة، مش من الأول. (Build 52) */
    fun resumeSpeech() = startSpeech(resume = true)

    private fun startSpeech(resume: Boolean) {
        if (!resume) {
            // (Build 55: اللقطة أولاً — التحديد الحي ممكن يكون اتلغى لما الكيبورد اتقفل.)
            val text = pendingSpeakText?.takeIf { it.isNotBlank() } ?: effectiveSpeakText().trim()
            if (text.isBlank()) {
                speakStatus = "مفيش نص — اكتب نص أو استخرجه من ملف أو صورة أولاً."
                return
            }
        }
        // مهمة واحدة في المرة (تفريغ أو صوت) — لو مهمة شغالة، ارفض الجديدة.
        if (TranscriptionStore.state.value.running || SpeechStore.state.value.running) {
            speakStatus = "في مهمة شغالة دلوقتي — استنى لحد ما تخلص"
            return
        }
        viewModelScope.launch(Dispatchers.IO) {
            // (Build 52: الاستكمال — النص من الحالة المحفوظة، مش من الخانة.)
            val partial = if (resume) repo.loadSpeechPartial() else null
            if (resume && partial == null) {
                withContext(Dispatchers.Main) { speakStatus = "مفيش توليد ناقص تكمّله" }
                return@launch
            }
            // (Build 55: التوليد الجديد بيقرأ من اللقطة؛ الاستكمال بيقرأ من الحالة
            // المحفوظة بس، ولو نصها فاضي بيرجع للنص الحي مش للقطة.)
            val text = partial?.text?.trim().orEmpty().ifBlank {
                if (resume) effectiveSpeakText().trim()
                else pendingSpeakText?.takeIf { it.isNotBlank() } ?: effectiveSpeakText().trim()
            }
            if (text.isBlank()) {
                withContext(Dispatchers.Main) { speakStatus = "مفيش نص — اكتب نص أو استخرجه من ملف أو صورة أولاً." }
                return@launch
            }
            // النص بيتبعت للسيرفس كملف عشان مفيش حد لحجم الـ Intent.
            val inputFile = File(getApplication<Application>().cacheDir, "speech-input.txt")
            try {
                inputFile.writeText(text)
            } catch (e: Exception) {
                withContext(Dispatchers.Main) { speakStatus = "مش قادر أجهّز النص" }
                return@launch
            }
            withContext(Dispatchers.Main) {
                // فحص تاني قبل التشغيل (ممكن مهمة تكون بدأت أثناء تجهيز الملف).
                if (TranscriptionStore.state.value.running || SpeechStore.state.value.running) {
                    speakStatus = "في مهمة شغالة دلوقتي — استنى لحد ما تخلص"
                    return@withContext
                }
                audioFile = null
                activeVoiceProvider = ""
                voiceFallbackNotice = null
                speakStatus = "بنبدأ…"
                // (Build 52: الاستكمال — حط النص المحفوظ في الخانة،
                // وصفّر علامة الناقص عند بدء توليد جديد.)
                if (resume) onSpeakTextChanged(TextFieldValue(text))
                if (!resume) {
                    hasSpeechPartial = false
                    speechPartialCompleted = 0
                    speechPartialTotal = 0
                }
                speakPhase = ""
                speakChunkCurrent = 0
                speakChunkTotal = 0
                isSpeaking = true
                hasGeneratedSpeech = true
                // توليد الصوت بيشتغل في فورجراوند سيرفس عشان يكمّل في الخلفية.
                // لو السيرفس مقدرش يبدأ، نرجّع الحالة بدل ما الشاشة تفضل تلف على الفاضي.
                // (Build 55: اللقطة اتستخدمت خلاص — متسربش لتوليد بعد كده.)
                pendingSpeakText = null
                try {
                    TranscriptionService.startSpeech(
                        getApplication(), inputFile, voiceName, languageCode(), style, gender, resume
                    )
                } catch (e: Exception) {
                    isSpeaking = false
                    speakStatus = "مش قادر أشغّل توليد الصوت — جرّب تاني"
                }
                // مراقبة مباشرة لحالة التوليد: بتنسخ حالة المتجر للشاشة كل ثانية
                // لحد ما المهمة تخلص — لو المتابعة الأساسية وقفت، دي بتكمّل مكانها.
                // (Build 41: المراقب كان بيخرج من أول لفة لو السيرفس لسه مبدأش،
                // فماكانش بيوصل أي تحديث للشاشة — دلوقتي بيستنى لحد ما المهمة تبدأ فعلاً.)
                speechWatchJob?.cancel()
                speechWatchJob = viewModelScope.launch {
                    var seenRunning = false
                    while (true) {
                        val st = SpeechStore.state.value
                        if (st.running) seenRunning = true
                        if (seenRunning) isSpeaking = st.running
                        isAudioSaved = settings.isAudioSaved
                        if (st.status.isNotBlank()) speakStatus = st.status
                        speakPhase = st.phase
                        speakChunkCurrent = st.currentChunk
                        speakChunkTotal = st.totalChunks
                        if (st.provider.isNotBlank()) activeVoiceProvider = st.provider
                        if (st.audioPath.isNotBlank()) onNewAudioFile(File(st.audioPath), st.kind)
                        hasSpeechPartial = st.hasPartial
                        speechPartialCompleted = st.partialCompleted
                        speechPartialTotal = st.partialTotal
                        if (seenRunning && !st.running) break
                        delay(1000)
                    }
                }
            }
        }
    }

    fun playAudio() {
        // (Build 57: التشغيل المباشر — استئناف من نفس المقطع والمكان.)
        if (isLivePlaying) {
            if (isPaused && livePlayer != null) {
                try {
                    livePlayer?.seekTo(livePausedOffsetMs)
                    livePlayer?.start()
                    isPlaying = true
                    isPaused = false
                    startPositionPolling()
                } catch (e: Exception) {
                    speakStatus = "مش قادر أشغّل الصوت: ${e.message ?: ""}"
                }
            } else if (isLiveWaiting && liveCurrentIndex + 1 < liveSegments.size) {
                // مستني وكان فيه مقطع نزل — شغّله فورًا من غير ما تستنى المراقب.
                isLiveWaiting = false
                playLiveSegment(liveCurrentIndex + 1, 0)
            }
            return
        }
        // (Build 54: لو متوقف مؤقتًا، كمّل من نفس المكان مش من الأول.)
        if (isPaused && player != null) {
            try {
                player?.seekTo(pausedPositionMs)
                player?.start()
                isPlaying = true
                isPaused = false
                startPositionPolling()
            } catch (e: Exception) {
                speakStatus = "مش قادر أشغّل الصوت: ${e.message ?: ""}"
            }
            return
        }
        if (isPlaying) return
        // لو مفيش صوت كامل لسه بس فيه جزء مولّد، زرار التشغيل يشغّل الجزء.
        if (audioFile == null && playingFile == null && hasSpeechPartial) {
            playPartialAudio()
            return
        }
        val file = audioFile ?: playingFile ?: return
        playFileFresh(file)
    }

    /** يشغّل ملف من قائمة «الصوتيات» (صوت عادي أو بودكاست) ويخليه الصوت الحالي
     *  عشان «حمّل الصوت» و«حفظ في التطبيق» يشتغلوا عليه. (Build 55) */
    fun playAudioFile(file: File) {
        if (isPlaying && playingFile == file) {
            pauseAudio()
            return
        }
        if (isPaused && playingFile == file) {
            playAudio()
            return
        }
        audioFile = file
        playFileFresh(file)
    }

    /** يشغّل ملف صوت من الأول في مشغّل جديد — للصوت الكامل والجزء المحفوظ. (Build 54) */
    private fun playFileFresh(file: File) {
        try {
            releasePlayer()
            player = MediaPlayer().apply {
                setDataSource(file.absolutePath)
                setOnCompletionListener {
                    onPlaybackFinished()
                }
                prepare()
                start()
            }
            playingFile = file
            isPlaying = true
            isPaused = false
            pausedPositionMs = 0
            playPositionMs = 0
            playDurationMs = try { player?.duration ?: 0 } catch (e: Exception) { 0 }
            startPositionPolling()
        } catch (e: Exception) {
            speakStatus = "مش قادر أشغّل الصوت: ${e.message ?: ""}"
        }
    }

    /** إيقاف مؤقت — بيحفظ المكان عشان «تشغيل» تكمّل منه. (Build 54) */
    fun pauseAudio() {
        // (Build 57: الإيقاف المؤقت في المباشر بيوقف الصوت بس — التوليد بيكمّل.)
        if (isLivePlaying) {
            val p = livePlayer ?: return
            if (!isPlaying) return
            try {
                livePausedOffsetMs = p.currentPosition
                p.pause()
            } catch (e: Exception) {
            }
            stopPositionPolling()
            playPositionMs = liveBaseMs + livePausedOffsetMs
            isPlaying = false
            isPaused = true
            return
        }
        val p = player ?: return
        if (!isPlaying) return
        try {
            pausedPositionMs = p.currentPosition
            p.pause()
        } catch (e: Exception) {
        }
        stopPositionPolling()
        playPositionMs = pausedPositionMs
        isPlaying = false
        isPaused = true
    }

    /** يقدّم/يأخّر التشغيل — شغال أثناء التشغيل وأثناء الإيقاف المؤقت. (Build 54) */
    fun seekAudioTo(ms: Int) {
        // (Build 57: التقديم في المباشر بينطّط بين المقاطع المتاحة.)
        if (isLivePlaying) {
            liveSeekTo(ms)
            return
        }
        val p = player ?: return
        val target = clampSeekMs(ms, try { p.duration } catch (e: Exception) { 0 })
        isSeekingAudio = false
        try {
            p.seekTo(target)
            playPositionMs = target
            if (isPaused) pausedPositionMs = target
        } catch (e: Exception) {
        }
    }

    /** أثناء جرّ شريط التقديم: حرّك المؤشر على الشاشة بس من غير ما ننطّط المشغّل. (Build 54) */
    fun onSeekDrag(ms: Int) {
        isSeekingAudio = true
        playPositionMs = clampSeekMs(ms, playDurationMs)
    }

    /** يحدّد موضع التقديم جوه [0, المدة] — منطق نقي بيتختبر لوحده. (Build 54) */
    private fun clampSeekMs(ms: Int, durationMs: Int): Int =
        ms.coerceIn(0, maxOf(0, durationMs))

    /** يشغّل الجزء اللي اتولد قبل ما التوليد يقف — من ملف المقاطع المحفوظ،
     *  من غير ما يمسّ الصوت الكامل. (Build 54) */
    fun playPartialAudio() {
        if (isSpeaking || isExtracting) return
        viewModelScope.launch(Dispatchers.IO) {
            val pcm = repo.loadSpeechPartialPcm()
            if (pcm == null) {
                withContext(Dispatchers.Main) { speakStatus = "مفيش جزء محفوظ" }
                return@launch
            }
            val wavFile = File(getApplication<Application>().cacheDir, "partial-speech.wav")
            try {
                wavFile.writeBytes(AudioUtils.pcmToWav(pcm, 24000))
            } catch (e: Exception) {
                withContext(Dispatchers.Main) { speakStatus = "مش قادر أجهّز الجزء المحفوظ" }
                return@launch
            }
            withContext(Dispatchers.Main) { playFileFresh(wavFile) }
        }
    }

    /** يحدّث موضع التشغيل على الشاشة كل نص ثانية طول ما الصوت شغال. (Build 54)
     *  (Build 57: في المباشر الموضع = المقاطع اللي خلصت + موضع المقطع الحالي،
     *  والمدة = كل المقاطع المتاحة لحد دلوقتي.) */
    private fun startPositionPolling() {
        stopPositionPolling()
        positionPollJob = viewModelScope.launch {
            while (isPlaying) {
                try {
                    val p = if (isLivePlaying) livePlayer else player
                    if (p != null && !isSeekingAudio) {
                        playPositionMs = (if (isLivePlaying) liveBaseMs else 0) + p.currentPosition
                        playDurationMs = if (isLivePlaying) liveQueuedMs else p.duration
                    }
                } catch (e: Exception) {
                }
                delay(500)
            }
        }
    }

    private fun stopPositionPolling() {
        positionPollJob?.cancel()
        positionPollJob = null
    }

    private fun onPlaybackFinished() {
        stopPositionPolling()
        isPlaying = false
        isPaused = false
        pausedPositionMs = 0
        playPositionMs = 0
    }

    /** يوقف المشغّل خالص ويمسح موضعه — للاستخدام الداخلي قبل تحميل ملف جديد. (Build 54) */
    private fun releasePlayer() {
        // (Build 57: أي تشغيل عادي جديد بيقفل المباشر الأول.)
        stopLivePlayback()
        stopPositionPolling()
        try {
            player?.stop()
        } catch (ignored: Exception) {
        }
        try {
            player?.release()
        } catch (ignored: Exception) {
        }
        player = null
        playingFile = null
        isPlaying = false
        isPaused = false
        pausedPositionMs = 0
        playPositionMs = 0
        playDurationMs = 0
    }

    fun stopAudio() {
        releasePlayer()
    }

    // ---------- التشغيل المباشر أثناء التوليد (Build 57) ----------
    // الفكرة: التوليد بيضيف مقاطع لملف الـ PCM المحفوظ أول بأول، والمشغّل
    // المباشر بيقرأ البايتات الجديدة كل ثانية ويحوّلها لملفات WAV صغيرة
    // (مقطع ورا مقطع) ويشغّلها ورا بعض — فالمستخدم يسمع اللي اتولد
    // والتوليد لسه شغال، من غير ما يستنى الملف كله.

    /** مقطع مباشر واحد — ملف WAV صغير من بايتات PCM جديدة. */
    private data class LiveSegment(val file: File, val pcmBytes: Long, val durationMs: Int)

    /** التشغيل المباشر شغال (بيسمع والمقاطع بتتولد). */
    var isLivePlaying by mutableStateOf(false)
        private set
    /** التشغيل المباشر خلّص المقاطع المتاحة وبيستنى المقطع اللي بعده. */
    var isLiveWaiting by mutableStateOf(false)
        private set

    private var livePlayer: MediaPlayer? = null
    private var liveWatchJob: Job? = null
    private val liveSegments = mutableListOf<LiveSegment>()
    private var liveCurrentIndex = 0
    /** مجموع مدد المقاطع اللي قبل المقطع الحالي — لموضع شريط التقديم. */
    private var liveBaseMs = 0
    /** مجموع مدد كل المقاطع المتاحة لحد دلوقتي — المدة اللي بيوريها الشريط. */
    private var liveQueuedMs = 0
    /** بايتات PCM اللي اتحوّلت لمقاطع مباشرة لحد دلوقتي. */
    private var liveQueuedPcmBytes = 0L
    /** المقطع الأخير من الملف النهائي اتضاف للقائمة. */
    private var liveFinalAppended = false
    /** إمتى التوليد اتلاحظ إنه خلص (عشان نستنى الملف النهائي شوية). */
    private var liveGenEndedAt = 0L
    /** مكان الإيقاف المؤقت في التشغيل المباشر (الإزاحة جوه المقطع الحالي). */
    private var livePausedOffsetMs = 0

    /** يحوّل بايتات PCM جديدة لملف WAV صغير في قائمة التشغيل المباشر. */
    private fun writeLiveSegment(pcm: ByteArray): LiveSegment {
        val index = liveSegments.size
        val file = File(getApplication<Application>().cacheDir, "live-seg-$index.wav")
        file.writeBytes(AudioUtils.pcmToWav(pcm, 24000))
        return LiveSegment(file, pcm.size.toLong(), AudioUtils.pcm16MonoDurationMs(pcm.size.toLong()))
    }

    /** يبدأ التشغيل المباشر: يشغّل المقاطع اللي اتولدت لحد دلوقتي، والمقاطع
     *  الجديدة بتنزل ورا بعضها لوحدها طول ما التوليد شغال. (Build 57) */
    fun startLivePlayback() {
        if (isLivePlaying) return
        // لو صوت عادي شغال، وقّفه الأول عشان المباشر ياخد المشغّل.
        if (isPlaying || isPaused) releasePlayer()
        viewModelScope.launch(Dispatchers.IO) {
            val pcm = repo.loadSpeechPartialPcm()
            if (pcm == null || pcm.isEmpty()) {
                withContext(Dispatchers.Main) { speakStatus = "لسه مفيش مقطع جاهز — استنى شوية" }
                return@launch
            }
            val first = writeLiveSegment(pcm)
            withContext(Dispatchers.Main) {
                liveSegments.clear()
                liveSegments.add(first)
                liveQueuedPcmBytes = pcm.size.toLong()
                liveQueuedMs = first.durationMs
                liveCurrentIndex = 0
                liveBaseMs = 0
                liveFinalAppended = false
                liveGenEndedAt = 0L
                isLivePlaying = true
                isLiveWaiting = false
                playLiveSegment(0, 0)
                startLiveWatch()
            }
        }
    }

    /** يشغّل مقطع مباشر من القائمة — من غير ما يمسّ المشغّل العادي. (Build 57) */
    private fun playLiveSegment(index: Int, offsetMs: Int, autoStart: Boolean = true) {
        val seg = liveSegments.getOrNull(index) ?: return
        try {
            try {
                livePlayer?.stop()
            } catch (ignored: Exception) {
            }
            try {
                livePlayer?.release()
            } catch (ignored: Exception) {
            }
            livePlayer = MediaPlayer().apply {
                setDataSource(seg.file.absolutePath)
                setOnCompletionListener { onLiveSegmentFinished() }
                prepare()
                if (offsetMs > 0) seekTo(offsetMs)
                if (autoStart) start()
            }
            liveCurrentIndex = index
            liveBaseMs = liveSegments.take(index).sumOf { it.durationMs }
            playDurationMs = liveQueuedMs
            playPositionMs = liveBaseMs + offsetMs
            isPlaying = autoStart
            isPaused = !autoStart
            if (autoStart) startPositionPolling()
        } catch (e: Exception) {
            speakStatus = "مش قادر أشغّل الصوت: ${e.message ?: ""}"
        }
    }

    /** مقطع مباشر خلص — اللي بعده، أو استنى، أو اقفل المباشر. (Build 57) */
    private fun onLiveSegmentFinished() {
        if (!isLivePlaying) return
        when (liveNextAction(liveSegments.size, liveCurrentIndex, isSpeaking)) {
            LiveNextAction.PLAY_NEXT -> playLiveSegment(liveCurrentIndex + 1, 0)
            LiveNextAction.WAIT -> {
                isLiveWaiting = true
                isPlaying = false
                isPaused = false
                stopPositionPolling()
                playPositionMs = liveQueuedMs
            }
            LiveNextAction.END -> endLivePlayback()
        }
    }

    /** مراقب التشغيل المباشر: كل ثانية يشوف لو مقطع جديد نزل، ولو التوليد
     *  خلص يضيف المقطع الأخير من الملف النهائي. (Build 57) */
    private fun startLiveWatch() {
        liveWatchJob?.cancel()
        liveWatchJob = viewModelScope.launch {
            while (isLivePlaying) {
                delay(1000)
                if (!isLivePlaying) break
                // 1) مقاطع جديدة من ملف الـ PCM المحفوظ.
                if (!liveFinalAppended) {
                    val partialLen = withContext(Dispatchers.IO) { repo.partialPcmLength() }
                    if (!isLivePlaying) break
                    if (liveHasNewBytes(partialLen, liveQueuedPcmBytes)) {
                        val newBytes = withContext(Dispatchers.IO) {
                            repo.loadSpeechPartialPcmSince(liveQueuedPcmBytes)
                        }
                        if (!isLivePlaying) break
                        if (newBytes != null && newBytes.isNotEmpty()) {
                            val seg = withContext(Dispatchers.IO) { writeLiveSegment(newBytes) }
                            liveSegments.add(seg)
                            liveQueuedPcmBytes += newBytes.size.toLong()
                            liveQueuedMs += seg.durationMs
                            if (isLivePlaying) playDurationMs = liveQueuedMs
                            if (isLiveWaiting && liveCurrentIndex + 1 < liveSegments.size) {
                                isLiveWaiting = false
                                playLiveSegment(liveCurrentIndex + 1, 0)
                            }
                        }
                    }
                }
                // 2) التوليد خلص؟ ضيف المقطع الأخير من الملف النهائي مرة واحدة.
                if (!isSpeaking && !liveFinalAppended) {
                    val final = audioFile
                    if (final != null && final.exists()) {
                        val remainder = withContext(Dispatchers.IO) { readLiveFinalRemainder(final) }
                        if (!isLivePlaying) break
                        if (remainder != null && remainder.isNotEmpty()) {
                            val seg = withContext(Dispatchers.IO) { writeLiveSegment(remainder) }
                            liveSegments.add(seg)
                            liveQueuedPcmBytes += remainder.size.toLong()
                            liveQueuedMs += seg.durationMs
                            if (isLivePlaying) playDurationMs = liveQueuedMs
                            if (isLiveWaiting && liveCurrentIndex + 1 < liveSegments.size) {
                                isLiveWaiting = false
                                playLiveSegment(liveCurrentIndex + 1, 0)
                            }
                        }
                        liveFinalAppended = true
                        break
                    } else {
                        // التوليد خلص من غير ملف نهائي (اتلغى أو فشل) — استنى شوية
                        // للملف وبعدين سيب القائمة تخلص زي التشغيل الجزئي.
                        if (liveGenEndedAt == 0L) liveGenEndedAt = System.currentTimeMillis()
                        else if (System.currentTimeMillis() - liveGenEndedAt > 3000) break
                    }
                }
            }
        }
    }

    /** بايتات المقطع الأخير من ملف WAV نهائي — اللي مش في ملف المقاطع المحفوظ
     *  (ملف المقاطع مبيتحدّثش بالمقطع الأخير، لكن الملف النهائي فيه الكل). (Build 57) */
    private fun readLiveFinalRemainder(finalFile: File): ByteArray? {
        return try {
            val bytes = finalFile.readBytes()
            if (bytes.size <= 44) return null
            val pcmSize = bytes.size - 44L
            val remainder = liveFinalRemainder(pcmSize, liveQueuedPcmBytes)
            if (remainder <= 0L) return null
            bytes.copyOfRange(bytes.size - remainder.toInt(), bytes.size)
        } catch (e: Exception) {
            null
        }
    }

    /** يقدّم/يأخّر في التشغيل المباشر — بيلاقي المقطع اللي فيه الهدف. (Build 57) */
    private fun liveSeekTo(ms: Int) {
        if (liveSegments.isEmpty() || liveQueuedMs <= 0) return
        val target = ms.coerceIn(0, liveQueuedMs)
        if (target >= liveQueuedMs) {
            if (isSpeaking) {
                // آخر الصوت المتاح — استنى المقطع اللي بعده.
                isLiveWaiting = true
                isPlaying = false
                isPaused = false
                stopPositionPolling()
                playPositionMs = liveQueuedMs
            }
            return
        }
        val mapping = liveSeekMapping(liveSegments.map { it.durationMs }, target) ?: return
        val wasPlaying = isPlaying
        val wasWaiting = isLiveWaiting
        isLiveWaiting = false
        playLiveSegment(mapping.first, mapping.second, autoStart = wasPlaying || wasWaiting)
        if (!wasPlaying && !wasWaiting) {
            livePausedOffsetMs = mapping.second
            playPositionMs = target
        }
    }

    /** يقفل التشغيل المباشر بعد ما الصوت خلص — من غير ما يمسّ الصوت النهائي. (Build 57) */
    private fun endLivePlayback() {
        stopLivePlayback()
        isPlaying = false
        isPaused = false
        playPositionMs = 0
    }

    /** يوقف التشغيل المباشر خالص ويمسح مقاطعه المؤقتة. (Build 57) */
    private fun stopLivePlayback() {
        liveWatchJob?.cancel()
        liveWatchJob = null
        try {
            livePlayer?.stop()
        } catch (ignored: Exception) {
        }
        try {
            livePlayer?.release()
        } catch (ignored: Exception) {
        }
        livePlayer = null
        isLivePlaying = false
        isLiveWaiting = false
        // مسح ملفات المقاطع المؤقتة (الصوت النهائي محفوظ في خانته مش هنا).
        val files = liveSegments.map { it.file }
        liveSegments.clear()
        liveCurrentIndex = 0
        liveBaseMs = 0
        liveQueuedMs = 0
        liveQueuedPcmBytes = 0L
        liveFinalAppended = false
        liveGenEndedAt = 0L
        viewModelScope.launch(Dispatchers.IO) {
            files.forEach {
                try {
                    it.delete()
                } catch (ignored: Exception) {
                }
            }
        }
    }

    // ---------- استخراج نص من ملف أو صورة ----------
    var isExtracting by mutableStateOf(false)
        private set
    /** مهمة استخراج النص الشغالة — عشان زرار الإيقاف يقدر يلغيها وهي بتقرأ PDF أو صورة. */
    private var extractJob: Job? = null

    /** يلغي استخراج النص الشغال ويرجّع الشاشة لحالتها الطبيعية. */
    fun cancelExtraction() {
        extractJob?.cancel()
        extractJob = null
        isExtracting = false
        speakStatus = "اتوقف استخراج النص — تقدر تختار ملف تاني أو تكتب النص بنفسك"
    }

    fun extractFromPdf(file: File) {
        extractJob?.cancel()
        extractJob = viewModelScope.launch(Dispatchers.IO) {
            try {
            isExtracting = true
            speakStatus = "بنقرأ ملف PDF…"
            val text = PdfText.extractText(getApplication(), file)
            if (!text.isNullOrBlank() && text.trim().length >= 100) {
                withContext(Dispatchers.Main) {
                    onSpeakTextChanged(TextFieldValue(text.trim()))
                    speakStatus = "اتقرأ النص من PDF ✔"
                    isExtracting = false
                }
                return@launch
            }
            // PDF مصوّر (سكانر): نقرأ الصفحات كصور — 5 صفحات في نفس الوقت
            // (كل صفحة مستقلة، والنتيجة بتتجمع بنفس ترتيب الصفحات).
            // renderPageToBitmap بيفتح ملف جديد لكل صفحة، فالتوازي آمن.
            val pages = PdfText.pageCount(file)
            val maxPages = minOf(pages, 10)
            val pageTexts = arrayOfNulls<String>(maxPages)
            // (Build 42: لو قراءة الصفحات فشلت من الخدمة نفسها، لازم الرسالة تقول كده
            // بدل «جرّب صورة أوضح» — المشكلة مش في الصورة.)
            val ocrFailed = AtomicBoolean(false)
            speakStatus = "بنقرأ صفحات PDF كصور…"
            for (window in (0 until maxPages).chunked(5)) {
                speakStatus = "بنقرأ صفحات PDF كصور… (صفحة ${window.first() + 1} من $maxPages)"
                coroutineScope {
                    window.map { page ->
                        async {
                            val bitmap = PdfText.renderPageToBitmap(file, page) ?: return@async
                            repo.ocrImage(bitmap, apiKey.trim(), ocrSpaceApiKey.trim(), effectiveOcrReader()) { speakStatus = it }
                                .onSuccess { if (it.isNotBlank()) pageTexts[page] = it }
                                .onFailure { ocrFailed.set(true) }
                        }
                    }.awaitAll()
                }
            }
            val out = StringBuilder()
            for (pageText in pageTexts) {
                if (pageText != null) out.append(pageText).append("\n")
            }
            withContext(Dispatchers.Main) {
                isExtracting = false
                if (out.isNotBlank()) {
                    onSpeakTextChanged(TextFieldValue(out.toString().trim()))
                    speakStatus = "اتقرأ النص من صفحات PDF ✔"
                } else if (ocrFailed.get()) {
                    speakStatus = "خدمة القراءة مشغولة دلوقتي — جرّب تاني بعد شوية"
                } else {
                    speakStatus = "مش قادر أقرأ نص من الملف ده — جرّب صورة أوضح"
                }
            }
            } finally {
                // لو الاستخراج اتلغى (زرار إيقاف) الكود اللي فوق مبيكملش،
                // فلازم نرجّع الحالة هنا عشان الشاشة متفضلش تلف على الفاضي.
                withContext(Dispatchers.Main + NonCancellable) { isExtracting = false }
            }
        }
    }

    fun extractFromImage(bitmap: Bitmap) {
        extractJob?.cancel()
        extractJob = viewModelScope.launch(Dispatchers.IO) {
            try {
            isExtracting = true
            speakStatus = "بنقرأ النص من الصورة…"
            val result = repo.ocrImage(bitmap, apiKey.trim(), ocrSpaceApiKey.trim(), effectiveOcrReader()) { speakStatus = it }
            withContext(Dispatchers.Main) {
                isExtracting = false
                result
                    .onSuccess {
                        if (it.isBlank()) {
                            speakStatus = "مفيش نص واضح في الصورة — جرّب صورة أوضح"
                        } else {
                            onSpeakTextChanged(TextFieldValue(it))
                            speakStatus = "اتقرأ النص من الصورة ✔"
                        }
                    }
                    .onFailure {
                        speakStatus = it.message ?: "حصل خطأ"
                    }
            }
            } finally {
                withContext(Dispatchers.Main + NonCancellable) { isExtracting = false }
            }
        }
    }

    // ---------- حفظ في التنزيلات ----------
    fun saveTextFile(context: Context, text: String, fileName: String): String {
        return try {
            saveBytesToDownloads(context, fileName, "text/plain", text.toByteArray(Charsets.UTF_8))
                ?: "مش قادر أحفظ الملف"
        } catch (e: Exception) {
            "مش قادر أحفظ الملف: ${e.message ?: ""}"
        }
    }

    fun downloadAudio(context: Context): String {
        val file = audioFile ?: return "مفيش صوت جاهز للتحميل"
        return try {
            // (Build 55: اسم الملف بيوضّح نوع الصوت — اللي اتولد أو اتشغّل آخر مرة.)
            val prefix = if (file == podcastAudioFile) "podcast" else "voice"
            val name = "${prefix}_${System.currentTimeMillis()}.wav"
            saveBytesToDownloads(context, name, "audio/x-wav", file.readBytes())
                ?: "مش قادر أحفظ الصوت"
        } catch (e: Exception) {
            "مش قادر أحفظ الصوت: ${e.message ?: ""}"
        }
    }

    private fun saveBytesToDownloads(
        context: Context,
        fileName: String,
        mimeType: String,
        bytes: ByteArray
    ): String? {
        return try {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                val values = ContentValues().apply {
                    put(MediaStore.Downloads.DISPLAY_NAME, fileName)
                    put(MediaStore.Downloads.MIME_TYPE, mimeType)
                    put(MediaStore.Downloads.RELATIVE_PATH, Environment.DIRECTORY_DOWNLOADS)
                }
                val uri = context.contentResolver.insert(
                    MediaStore.Downloads.EXTERNAL_CONTENT_URI, values
                ) ?: return null
                context.contentResolver.openOutputStream(uri)?.use { it.write(bytes) }
                "اتحفظ في مجلد التنزيلات: $fileName"
            } else {
                val dir = Environment.getExternalStoragePublicDirectory(Environment.DIRECTORY_DOWNLOADS)
                if (!dir.exists()) dir.mkdirs()
                val out = File(dir, fileName)
                out.writeBytes(bytes)
                "اتحفظ في مجلد التنزيلات: $fileName"
            }
        } catch (e: Exception) {
            null
        }
    }

    // ---------- فحص التحديث (Build 53) ----------
    /** رسالة نتيجة فحص التحديث اللي بتظهر في الإعدادات. */
    var updateCheckMessage by mutableStateOf("")
        private set
    /** true لو فحص التحديث شغال دلوقتي (عشان الزرار يتعطل). */
    var isCheckingUpdate by mutableStateOf(false)
        private set
    /** رابط تحميل أحدث نسخة (بيظهر بس لو فيه تحديث جديد). */
    var updateDownloadUrl by mutableStateOf("")
        private set

    /** يفحص من GitHub لو فيه نسخة جديدة من التطبيق (بمقارنة التواريخ). */
    fun checkForUpdate() {
        if (isCheckingUpdate) return
        viewModelScope.launch {
            isCheckingUpdate = true
            updateDownloadUrl = ""
            updateCheckMessage = "بنتأكد من التحديث…"
            repo.checkForUpdate()
                .onSuccess { info ->
                    if (info.available) {
                        updateDownloadUrl = info.downloadUrl
                        updateCheckMessage = "في تحديث جديد: ${info.tag}"
                    } else {
                        updateCheckMessage = "إنت على أحدث نسخة"
                    }
                }
                .onFailure {
                    updateCheckMessage = "تعذّر التحقق — جرّب تاني"
                }
            isCheckingUpdate = false
        }
    }

    // ---------- الاستهلاك (Build 54) ----------
    /** عدّادات الاستهلاك المحلي (من الـ repo — بتتعدّ لما الطلب ينجح فعلاً). */
    val usageStore get() = repo.usage
    /** بيزيد كل ما الاستهلاك يتحدّث — عشان شاشة الإعدادات تعيد رسم الأرقام. */
    var usageVersion by mutableStateOf(0)
        private set
    /** رصيد ElevenLabs الحقيقي من السيرفر (null = لسه متجابش أو مفيش مفتاح). */
    var elevenLabsBalance by mutableStateOf<GeminiRepository.ElevenLabsBalance?>(null)
        private set
    /** true لو جلب رصيد ElevenLabs شغال دلوقتي (عشان زرار «حدّث» يتعطل). */
    var isFetchingElevenLabsBalance by mutableStateOf(false)
        private set
    /** true لو آخر محاولة جلب رصيد ElevenLabs فشلت. */
    var elevenLabsBalanceError by mutableStateOf(false)
        private set
    /** رسالة بعد تصفير العدادات. */
    var usageResetMessage by mutableStateOf("")
        private set

    /** يحدّث أرقام الاستهلاك في الشاشة + يجيب رصيد ElevenLabs الحقيقي من السيرفر.
     *  بيتنده لما شاشة الإعدادات تتفتح، وكل ما المستخدم يدوس «حدّث».
     *  فشل الجلب مش بيقتل الشاشة — بيظهر «تعذّر جلب الرصيد» بس. */
    fun refreshUsage() {
        usageVersion++
        if (elevenLabsApiKey.isBlank() || isFetchingElevenLabsBalance) return
        viewModelScope.launch {
            isFetchingElevenLabsBalance = true
            elevenLabsBalanceError = false
            repo.fetchElevenLabsBalance(elevenLabsApiKey.trim())
                .onSuccess { elevenLabsBalance = it }
                .onFailure { elevenLabsBalanceError = true }
            isFetchingElevenLabsBalance = false
        }
    }

    /** يصفّر كل العدّادات المحلية (يدوي بس — مفيش تصفير تلقائي لما المفتاح يتغيّر،
     *  لأن مفتاح جديد في نفس الحساب/المشروع بيشارك نفس الليمت). */
    fun resetUsageCounters() {
        usageStore.resetAll()
        usageResetMessage = "اتصفّرت العدادات"
        usageVersion++
    }

    override fun onCleared() {
        super.onCleared()
        liveWatchJob?.cancel()
        try {
            livePlayer?.release()
        } catch (ignored: Exception) {
        }
        livePlayer = null
        try {
            player?.release()
        } catch (ignored: Exception) {
        }
        player = null
    }
}

// ---------- منطق التشغيل المباشر والمسح — نقي بيتختبر لوحده (Build 57) ----------

/** قرار التشغيل المباشر لما مقطع يخلص. */
internal enum class LiveNextAction { PLAY_NEXT, WAIT, END }

/** اللي بعده: مقطع تاني، أو استنى المقطع اللي بعده، أو اقفل المباشر. */
internal fun liveNextAction(queueSize: Int, currentIndex: Int, generating: Boolean): LiveNextAction =
    when {
        currentIndex + 1 < queueSize -> LiveNextAction.PLAY_NEXT
        generating -> LiveNextAction.WAIT
        else -> LiveNextAction.END
    }

/** لاقي المقطع والإزاحة جواه لموضع معين — null لو مفيش مقاطع. */
internal fun liveSeekMapping(durationsMs: List<Int>, targetMs: Int): Pair<Int, Int>? {
    if (durationsMs.isEmpty()) return null
    val total = durationsMs.sum()
    val target = targetMs.coerceIn(0, total)
    if (target >= total) return Pair(durationsMs.size - 1, durationsMs.last())
    var acc = 0
    for ((i, d) in durationsMs.withIndex()) {
        if (target < acc + d) return Pair(i, target - acc)
        acc += d
    }
    return Pair(durationsMs.size - 1, durationsMs.last())
}

/** بايتات المقطع الأخير من ملف WAV كامل — الفرق بين صوته الكامل واللي اتشغّل. */
internal fun liveFinalRemainder(wavPcmBytes: Long, queuedBytes: Long): Long =
    (wavPcmBytes - queuedBytes).coerceAtLeast(0L)

/** فيه بايتات جديدة من أول `queuedBytes`؟ */
internal fun liveHasNewBytes(fileLength: Long, queuedBytes: Long): Boolean =
    fileLength > queuedBytes

/** قرار مسح صوت محفوظ: إيه اللي يتمسح معاه. */
internal data class AudioDeleteEffects(
    val deleteLegacy: Boolean,
    val clearSavedFlag: Boolean,
    val deleteSavedText: Boolean
)

/** مسح خانة: ملف النسخ القديمة بيتمسح مع الصوت العادي بس، وعلامة الحفظ
 *  والنص المحفوظ بيتمسحوا بس لما الخانة التانية تكون فاضية. */
internal fun audioDeleteEffects(kind: String, otherSlotExists: Boolean): AudioDeleteEffects =
    AudioDeleteEffects(
        deleteLegacy = kind != "podcast",
        clearSavedFlag = !otherSlotExists,
        deleteSavedText = !otherSlotExists
    )
