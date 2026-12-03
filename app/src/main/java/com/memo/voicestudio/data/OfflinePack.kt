package com.memo.voicestudio.data

import android.content.Context
import com.k2fsa.sherpa.onnx.OfflineModelConfig
import com.k2fsa.sherpa.onnx.OfflineNemoEncDecCtcModelConfig
import com.k2fsa.sherpa.onnx.OfflineRecognizer
import com.k2fsa.sherpa.onnx.OfflineRecognizerConfig
import com.k2fsa.sherpa.onnx.OfflineTts
import com.k2fsa.sherpa.onnx.OfflineTtsConfig
import com.k2fsa.sherpa.onnx.OfflineTtsModelConfig
import com.k2fsa.sherpa.onnx.OfflineTtsVitsModelConfig
import com.k2fsa.sherpa.onnx.OfflineWhisperModelConfig
import com.k2fsa.sherpa.onnx.SileroVadModelConfig
import com.k2fsa.sherpa.onnx.Vad
import com.k2fsa.sherpa.onnx.VadModelConfig
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import okhttp3.OkHttpClient
import okhttp3.Request
import org.apache.commons.compress.archivers.tar.TarArchiveInputStream
import org.apache.commons.compress.compressors.bzip2.BZip2CompressorInputStream
import java.io.BufferedInputStream
import java.io.File
import java.io.FileInputStream
import java.io.FileOutputStream
import java.io.IOException

/**
 * حزمة "من غير نت" (Build 65 — sherpa-onnx، Apache-2.0):
 * تفريغ وصوت عربي بيشتغلوا على الموبايل نفسه من غير إنترنت ومن غير ليمت يومي،
 * بعد ما الموديلات تتحمّل مرة واحدة من الإعدادات.
 *
 * - التفريغ: FastConformer (nvidia/stt_ar_fastconformer_hybrid_large_pcd_v1.0)
 *   فرع CTC، int8 (krut42/voice-fastconformer-ar-ctc-int8 — 174 ميجا)، مدرّب على العربي وبيطلع
 *   تشكيل وعلامات ترقيم. على قراءة عربية (FLEURS ar_eg) خطأه ~8-10%
 *   مقابل ~50% لـ Whisper base، وعلى بودكاست مصري حقيقي ~31% من الكلمات
 *   غلط (مقابل ~32% لـ Whisper Large-v3-Turbo) — يعني مفهوم بس مش دقيق
 *   100% على المصري العامي. دي أحسن حاجة أوفلاين موجودة على الموبايل
 *   النهاردة؛ الصوت المصري نفسه لسه أونلاين بس (Edge / VoiceTuT / Gemini).
 *   قبله Silero VAD بيقسّم الصوت لمقاطع كلام (25 ثانية كحد أقصى للمقطع).
 * - الصوت: Piper بصوت vits-piper-ar_JO-SA_miro_V2-high — فصحى بجودة عالية،
 *   مش مصري. بيتقال كده في الواجهة صراحة. (Build 66: ميرو مش بيوقف عند
 *   الترقيم أصلاً، فالنص بيتجهّز قبل التوليد — مصري → فصحى، تقسيم جمل
 *   قصيرة، سرعة 0.85، و400 مللي صمت بين الجمل — شوف OfflineTextPrep.)
 *
 * الموديلات بتتحمّل من مصادرها الرسمية المجانية:
 * - FastConformer CTC من HuggingFace (krut42/voice-fastconformer-ar-ctc-int8)
 *   وملف tokens.txt من (mah92/sherpa-onnx-nemo-ctc-ar-fastconformer-... — نفس
 *   المفردات، 1025 توكن SentencePiece)
 * - Silero VAD من إصدارات sherpa-onnx على GitHub (asr-models)
 * - Piper من إصدارات sherpa-onnx على GitHub (tts-models)
 * وبتتخزن في filesDir/offline-pack (بتفضل بعد تحديث التطبيق).
 *
 * ملحوظة: ملفات Whisper base وكريم القديمة (Build 60) مش بتتحمّل تاني،
 * بس لو موجودة على الجهاز بتفضل شغالة كبديل احتياطي لو FastConformer
 * ما اشتغلش لأي سبب — وبيتحذف صوت كريم بس بعد ما ميرو يتحمّل بنجاح.
 */
class OfflinePack(context: Context, private val http: OkHttpClient) {

    companion object {
        const val FC_ORT_URL =
            "https://huggingface.co/krut42/voice-fastconformer-ar-ctc-int8/resolve/main/model.int8.onnx"
        const val FC_TOKENS_URL =
            "https://huggingface.co/mah92/sherpa-onnx-nemo-ctc-ar-fastconformer-hybrid-large-pcd-v1.0-non-streaming-2024-12-25/resolve/main/tokens.txt"
        const val VAD_URL =
            "https://github.com/k2-fsa/sherpa-onnx/releases/download/asr-models/silero_vad.onnx"
        const val PIPER_TAR_URL =
            "https://github.com/k2-fsa/sherpa-onnx/releases/download/tts-models/vits-piper-ar_JO-SA_miro_V2-high.tar.bz2"

        // الأحجام المتوقعة (بايت) — للتحقق إن الملف اتحمّل كامل مش ناقص.
        const val FC_ORT_BYTES = 173_888_072L
        const val FC_TOKENS_BYTES = 12_000L
        const val FC_TOKENS_MIN_BYTES = 10_000L
        const val VAD_BYTES = 643_854L
        const val VAD_MIN_BYTES = 500_000L
        const val PIPER_TAR_BYTES = 66_977_293L

        // (قديم — Build 60: مش بيتحمّل تاني، بس بيتفحص للبديل الاحتياطي.)
        const val WHISPER_ENCODER_BYTES = 29_120_534L
        const val WHISPER_DECODER_BYTES = 130_672_026L
        const val WHISPER_TOKENS_BYTES = 816_730L

        /** إجمالي تحميل الحزمة الجديدة مرة واحدة (تقريبي). */
        const val TOTAL_BYTES = FC_ORT_BYTES + FC_TOKENS_BYTES +
            VAD_BYTES + PIPER_TAR_BYTES

        /** المقطع الواحد للتفريغ من غير نت — أطول من كده الذاكرة بتتقل على الموبايل. */
        const val OFFLINE_SLICE_MS = 3L * 60L * 1000L

        /** أقصى طول لمقطع كلام واحد من الـ VAD (FastConformer بيحب المقاطع القصيرة). */
        const val VAD_MAX_SPEECH_SEC = 25f

        /** (Build 66: سرعة صوت ميرو — 1.0 كانت سريعة ونفَس واحد من غير وقفات؛
         *  0.85 أبطأ وأوضح، واتقاست على الجملة الثابتة قبل الشحن.) */
        const val OFFLINE_TTS_SPEED = 0.85f

        /** (Build 66: صمت حقيقي بين كل جملتين — ميرو مش بيوقف عند الترقيم
         *  أصلاً، فالصمت ده هو الوقفة الوحيدة اللي هيسمعها المستخدم.) */
        const val OFFLINE_SENTENCE_GAP_MS = 400

        /** لو الـ VAD مش متاح، المقاطع بتتقطّع نوافذ ثابتة بالطول ده (ثواني). */
        const val VAD_FALLBACK_WINDOW_SEC = 25

        /** (Build 67: حساسية فلتر الكلام — 0.5 كانت قاسية على الصوت المضغوط
         *  والواطي، فالفلتر كان بيقول "مفيش كلام" على فيديوهات فيها كلام
         *  فعلاً، والنتيجة كانت بتطلع فاضية. 0.32 ألين ولسه بيفلتر الصمت.) */
        const val VAD_THRESHOLD = 0.32f

        /** (Build 67: تطبيع الصوت الواطي قبل الفلتر والموديل — لو مستوى الصوت
         *  أقل من كده بنعلّيه لحد المستوى ده، بحد أقصى 6 أضعاف، عشان
         *  الفيديوهات الواطية متترميش. الصمت شبه التام مش بيتعلّى.) */
        const val VAD_TARGET_RMS = 0.10f
        const val VAD_MAX_GAIN = 6.0f
    }

    private val baseDir = File(context.filesDir, "offline-pack")
    private val asrDir = File(baseDir, "asr")
    private val vadDir = File(baseDir, "vad")
    private val whisperDir = File(baseDir, "whisper")
    private val piperDir = File(baseDir, "piper")
    private val cacheDir = context.cacheDir

    private fun fileOk(file: File, minBytes: Long): Boolean =
        file.isFile && file.length() >= minBytes

    /**
     * ملف موديل Piper الحالي — ميرو أولاً، كريم القديم بديل، وأي ملف
     * .onnx تاني أكبر واحد (عشان اسم الملف جوّا التار ممكن يختلف).
     */
    private fun piperModelFile(): File? {
        if (!piperDir.isDirectory) return null
        val onnx = piperDir.walkTopDown()
            .filter { it.isFile && it.name.endsWith(".onnx") }.toList()
        if (onnx.isEmpty()) return null
        return onnx.firstOrNull { it.name.contains("miro", ignoreCase = true) }
            ?: onnx.firstOrNull { it.name.contains("kareem", ignoreCase = true) }
            ?: onnx.maxByOrNull { it.length() }
    }

    private fun piperModelDir(): File? = piperModelFile()?.parentFile

    private fun piperReady(): Boolean {
        val modelFile = piperModelFile() ?: return false
        val modelDir = modelFile.parentFile ?: return false
        if (!fileOk(modelFile, 40_000_000L)) return false
        if (!File(modelDir, "tokens.txt").isFile) return false
        val espeak = File(modelDir, "espeak-ng-data")
        if (!espeak.isDirectory || (espeak.listFiles()?.isEmpty() != false)) return false
        return true
    }

    private fun miroReady(): Boolean =
        piperModelFile()?.name?.contains("miro", ignoreCase = true) == true && piperReady()

    /** ملفات FastConformer + VAD موجودة وكاملة. */
    fun fcReady(): Boolean {
        if (!fileOk(File(asrDir, "model.int8.onnx"), FC_ORT_BYTES)) return false
        if (!fileOk(File(asrDir, "tokens.txt"), FC_TOKENS_MIN_BYTES)) return false
        if (!fileOk(File(vadDir, "silero_vad.onnx"), VAD_MIN_BYTES)) return false
        return true
    }

    /** ملفات Whisper base القديمة موجودة وكاملة (بديل احتياطي بس). */
    fun whisperReady(): Boolean {
        if (!fileOk(File(whisperDir, "base-encoder.int8.onnx"), WHISPER_ENCODER_BYTES)) return false
        if (!fileOk(File(whisperDir, "base-decoder.int8.onnx"), WHISPER_DECODER_BYTES)) return false
        if (!fileOk(File(whisperDir, "base-tokens.txt"), WHISPER_TOKENS_BYTES / 2)) return false
        return true
    }

    /** الحزمة الجديدة كاملة (FastConformer + VAD + صوت ميرو). */
    fun isDownloaded(): Boolean = fcReady() && miroReady()

    /** الحزمة القديمة (Whisper + أي صوت Piper) موجودة — بديل احتياطي. */
    fun hasLegacyPack(): Boolean = whisperReady() && piperReady()

    /** في حزمة شغالة من غير نت — جديدة أو قديمة. */
    fun isUsable(): Boolean = isDownloaded() || hasLegacyPack()

    /** القديمة موجودة والجديدة لسه — محتاجة تحديث. */
    fun needsUpgrade(): Boolean = hasLegacyPack() && !isDownloaded()

    /** حجم اللي اتحمّل فعلاً من الحزمة الجديدة (للتقدم). */
    fun downloadedBytes(): Long {
        var total = 0L
        for (f in listOf(
            File(asrDir, "model.int8.onnx"),
            File(asrDir, "tokens.txt"),
            File(vadDir, "silero_vad.onnx")
        )) if (f.isFile) total += f.length()
        val tar = File(baseDir, "piper-miro.tar.bz2")
        if (tar.isFile) total += tar.length()
        if (miroReady()) {
            // بعد الفك، نحسب التار كامل (اتحمّل واتفك).
            total += PIPER_TAR_BYTES
        }
        return total.coerceAtMost(TOTAL_BYTES)
    }

    /**
     * تحميل موديلات الحزمة الجديدة مرة واحدة (مع استكمال لو التحميل وقف في النص).
     * onProgress(downloadedBytes, totalBytes, currentFileName) — بتتنده من ثريد الشبكة.
     * الإلغاء (من زر الإيقاف) بيوقف التحميل فورًا والملفات الناقصة بتتكمل بعدين.
     * ملفات Whisper القديمة مش بتتحمّل — بتفضل كبديل بس لو موجودة.
     */
    suspend fun download(onProgress: (downloaded: Long, total: Long, file: String) -> Unit) {
        withContext(Dispatchers.IO) {
            asrDir.mkdirs()
            vadDir.mkdirs()
            piperDir.mkdirs()
            var done = downloadedBytes()
            onProgress(done, TOTAL_BYTES, "")
            val jobs = listOf(
                Triple(FC_ORT_URL, File(asrDir, "model.int8.onnx"), FC_ORT_BYTES),
                Triple(FC_TOKENS_URL, File(asrDir, "tokens.txt"), FC_TOKENS_MIN_BYTES),
                Triple(VAD_URL, File(vadDir, "silero_vad.onnx"), VAD_BYTES)
            )
            for ((url, dest, expected) in jobs) {
                done += downloadFile(url, dest, expected) { chunk ->
                    onProgress(done + chunk, TOTAL_BYTES, dest.name)
                }
                onProgress(done, TOTAL_BYTES, dest.name)
            }
            // صوت Piper ميرو: ملف مضغوط tar.bz2 بيتفك بعد التحميل
            // (جواه الموديل + tokens + espeak-ng-data).
            val tarFile = File(baseDir, "piper-miro.tar.bz2")
            if (!miroReady()) {
                done += downloadFile(PIPER_TAR_URL, tarFile, PIPER_TAR_BYTES) { chunk ->
                    onProgress(done + chunk, TOTAL_BYTES, "صوت Piper")
                }
                onProgress(done, TOTAL_BYTES, "صوت Piper")
                extractTar(tarFile, piperDir)
                try { tarFile.delete() } catch (ignored: Exception) { }
                // ميرو جاهز — امسح كريم القديم عشان نوفر ~67 ميجا.
                deleteLegacyKareemDir()
            }
            onProgress(TOTAL_BYTES, TOTAL_BYTES, "")
            if (!isDownloaded()) {
                throw ProviderFailureException("التحميل خلص بس في ملفات ناقصة — جرّب تاني.")
            }
        }
    }

    /** يمسح مجلد صوت كريم القديم بس (بعد ما ميرو يبقى جاهز). */
    private fun deleteLegacyKareemDir() {
        if (!miroReady()) return
        if (!piperDir.isDirectory) return
        piperDir.walkTopDown()
            .filter { it.isFile && it.name.contains("kareem", ignoreCase = true) }
            .mapNotNull { it.parentFile }
            .distinct()
            .forEach { dir ->
                try { dir.deleteRecursively() } catch (ignored: Exception) { }
            }
    }

    /** تحميل ملف واحد مع استكمال — بيرجّع حجم الملف الكامل بعد النداء ده.
     *  onChunk بتتنده بإجمالي اللي اتحمّل من الملف ده لحد دلوقتي (شامل المستأنف). */
    private fun downloadFile(
        url: String,
        dest: File,
        expectedBytes: Long,
        onChunk: (chunkBytes: Long) -> Unit
    ): Long {
        if (fileOk(dest, expectedBytes)) return 0L
        val tmp = File(dest.parentFile, dest.name + ".tmp")
        var downloaded = if (tmp.isFile) tmp.length() else 0L
        val requestBuilder = Request.Builder().url(url)
        if (downloaded > 0) requestBuilder.header("Range", "bytes=$downloaded-")
        val call = http.newCall(requestBuilder.build())
        try {
            val response = call.execute()
            if (!response.isSuccessful && response.code != 206) {
                throw ProviderFailureException("التحميل فشل (${response.code}) — جرّب تاني.")
            }
            // السيرفر مردّش 206 يعني مش بيدعم الاستكمال — نبدأ من الأول.
            if (response.code != 206 && downloaded > 0) {
                tmp.delete()
                downloaded = 0L
            }
            val body = response.body ?: throw ProviderFailureException("التحميل فشل — مفيش رد.")
            FileOutputStream(tmp, downloaded > 0).use { out ->
                BufferedInputStream(body.byteStream()).use { input ->
                    val buffer = ByteArray(64 * 1024)
                    while (true) {
                        val read = input.read(buffer)
                        if (read < 0) break
                        out.write(buffer, 0, read)
                        downloaded += read
                        onChunk(downloaded)
                    }
                    out.flush()
                }
            }
            if (tmp.length() < expectedBytes) {
                throw ProviderFailureException("التحميل وقف في النص — جرّب تاني وهيكمّل من مكان ما وقف.")
            }
            if (!tmp.renameTo(dest)) {
                tmp.copyTo(dest, overwrite = true)
                tmp.delete()
            }
            return downloaded
        } catch (e: CancellationException) {
            try { call.cancel() } catch (ignored: Exception) { }
            throw e
        } catch (e: IOException) {
            throw ProviderFailureException("مفيش اتصال بالإنترنت — التحميل هيكمّل لما النت يرجع.")
        }
    }

    private fun extractTar(tarFile: File, destDir: File) {
        try {
            TarArchiveInputStream(BZip2CompressorInputStream(BufferedInputStream(FileInputStream(tarFile)))).use { tar ->
                var entry = tar.nextTarEntry
                while (entry != null) {
                    // أمان: أي مسار فيه ".." يتساب (ملفات مضغوطة خبيثة ممكن تطلع برّه المجلد).
                    val name = entry.name.replace("..", "")
                    val out = File(destDir, name)
                    if (entry.isDirectory) {
                        out.mkdirs()
                    } else {
                        out.parentFile?.mkdirs()
                        FileOutputStream(out).use { o -> tar.copyTo(o) }
                    }
                    entry = tar.nextTarEntry
                }
            }
        } catch (e: Exception) {
            throw ProviderFailureException("فك ملف الصوت فشل — جرّب التحميل تاني.")
        }
    }

    // ---------------- التفريغ من غير نت ----------------

    private fun newFastConformerRecognizer(): OfflineRecognizer {
        val config = OfflineRecognizerConfig(
            modelConfig = OfflineModelConfig(
                nemo = OfflineNemoEncDecCtcModelConfig(
                    model = File(asrDir, "model.int8.onnx").absolutePath
                ),
                tokens = File(asrDir, "tokens.txt").absolutePath,
                numThreads = 2,
                debug = false,
                provider = "cpu"
            )
        )
        return OfflineRecognizer(config = config)
    }

    /** (بديل احتياطي) Whisper base القديم — بيشتغل لو FastConformer ما اشتغلش. */
    private fun newWhisperRecognizer(): OfflineRecognizer {
        val config = OfflineRecognizerConfig(
            modelConfig = OfflineModelConfig(
                whisper = OfflineWhisperModelConfig(
                    encoder = File(whisperDir, "base-encoder.int8.onnx").absolutePath,
                    decoder = File(whisperDir, "base-decoder.int8.onnx").absolutePath,
                    language = "ar",
                    task = "transcribe"
                ),
                tokens = File(whisperDir, "base-tokens.txt").absolutePath,
                numThreads = 2,
                debug = false,
                provider = "cpu"
            )
        )
        return OfflineRecognizer(config = config)
    }

    /** إعادة عيّنة خطية بسيطة لـ 16kHz — الـ VAD بيشتغل على 16kHz بس. */
    private fun resampleTo16k(samples: FloatArray, sampleRate: Int): FloatArray {
        if (sampleRate == 16000) return samples
        val ratio = sampleRate / 16000.0
        val outLen = (samples.size / ratio).toInt().coerceAtLeast(1)
        val out = FloatArray(outLen)
        for (i in out.indices) {
            val pos = i * ratio
            val idx = pos.toInt().coerceIn(0, samples.size - 1)
            val frac = (pos - idx).toFloat()
            val a = samples[idx]
            val b = if (idx + 1 < samples.size) samples[idx + 1] else a
            out[i] = a + (b - a) * frac
        }
        return out
    }

    /** تقطيع لنوافذ ثابتة — بديل لو الـ VAD مش متاح. */
    private fun fixedWindows(samples: FloatArray, sampleRate: Int): List<FloatArray> {
        val window = VAD_FALLBACK_WINDOW_SEC * sampleRate
        if (samples.size <= window) return listOf(samples)
        val out = ArrayList<FloatArray>()
        var start = 0
        while (start < samples.size) {
            val end = minOf(start + window, samples.size)
            out.add(samples.copyOfRange(start, end))
            start = end
        }
        return out
    }

    /**
     * (Build 67: تطبيع مستوى الصوت — بنعلّي الصوت الواطي لحد مستوى معقول
     * قبل الفلتر والموديل، عشان الفيديوهات الواطية متترميش. بحد أقصى
     * 6 أضعاف، والصمت شبه التام (RMS أقل من 0.001) بيتساب زي ما هو
     * عشان ما نكبّرش الضوضاء. بيرجّع نفس المصفوفة لو الصوت كافي أصلاً.)
     */
    private fun normalizeLoudness(samples: FloatArray): FloatArray {
        if (samples.isEmpty()) return samples
        var sumSq = 0.0
        for (s in samples) sumSq += (s * s).toDouble()
        val rms = kotlin.math.sqrt(sumSq / samples.size)
        if (rms >= VAD_TARGET_RMS || rms < 0.001) return samples
        val gain = (VAD_TARGET_RMS / rms).toFloat().coerceAtMost(VAD_MAX_GAIN)
        if (gain <= 1.0f) return samples
        return FloatArray(samples.size) { i ->
            (samples[i] * gain).coerceIn(-1.0f, 1.0f)
        }
    }

    /**
     * تقسيم عينات 16kHz لمقاطع كلام بـ Silero VAD (25 ثانية كحد أقصى للمقطع).
     * بيرجّع null لو الـ VAD مش متاح (ساعتها بنستخدم نوافذ ثابتة)،
     * وقائمة فاضية لو مفيش كلام أصلاً في المقطع (صمت/موسيقى).
     */
    private fun vadSegments(samples16k: FloatArray): List<FloatArray>? {
        val vadFile = File(vadDir, "silero_vad.onnx")
        if (!fileOk(vadFile, VAD_MIN_BYTES)) return null
        var vad: Vad? = null
        try {
            vad = Vad(config = VadModelConfig(
                sileroVadModelConfig = SileroVadModelConfig(
                    model = vadFile.absolutePath,
                    threshold = VAD_THRESHOLD,
                    minSilenceDuration = 0.5f,
                    minSpeechDuration = 0.25f,
                    windowSize = 512,
                    maxSpeechDuration = VAD_MAX_SPEECH_SEC
                ),
                sampleRate = 16000,
                numThreads = 1,
                provider = "cpu"
            ))
            vad.acceptWaveform(samples16k)
            vad.flush()
            val out = ArrayList<FloatArray>()
            while (!vad.empty()) {
                val seg = vad.front()
                vad.pop()
                if (seg.samples.isNotEmpty()) out.add(seg.samples)
            }
            return out
        } catch (e: Exception) {
            return null
        } finally {
            try { vad?.release() } catch (ignored: Exception) { }
        }
    }

    /**
     * نتيجة التفريغ من غير نت — مع المحرك اللي اشتغل فعلاً، عشان الواجهة
     * تبيّن للمستخدم هو اتفرّغ بإيه. (Build 66: قبل كده كان التبديل
     * لـ Whisper بيحصل بصمت، فالمستخدم ماكانش يعرف النص ده طالع منين.)
     */
    data class OfflineTranscriptionResult(
        val text: String,
        /** "fastconformer" أو "whisper" — المحرك اللي فرّغ فعلاً. */
        val engine: String,
        /** true لو FastConformer كان المفروض يشتغل بس وقع وكمّلنا بـ Whisper. */
        val usedFallback: Boolean,
        /** سبب التبديل للبديل (لو حصل) — بيظهر للمستخدم. */
        val fallbackReason: String? = null,
        /** (Build 67: تشخيص فلتر الكلام — عدد مقاطع الكلام اللي الفلتر
         *  لقاها، وإجمالي مدة الكلام بالثواني — عشان الفشل الجاي يتشخّص
         *  من سكرين شوت.) */
        val vadSegments: Int = 0,
        val vadSpeechSeconds: Float = 0f,
        /** true لو الفلتر مالقاش أي كلام في مقطع وفرّغناه كله بنوافذ ثابتة. */
        val vadEmptyFallback: Boolean = false,
        /** مستوى الصوت قبل التطبيع (RMS) — عشان نفرّق الصامت عن الواضح. */
        val audioRms: Float = 0f,
        /** مدة الصوت الكلية بالثواني. */
        val totalDurationSeconds: Float = 0f,
        /** عدد النوافذ/المقاطع اللي اتبعتت للموديل فعلاً. */
        val windowsTried: Int = 0
    )

    /**
     * تشخيص التفريغ من غير نت — بيترد مع النتيجة الناجحة ومع الخطأ كمان.
     * (Build 68: قبل كده التشخيص كان بيتبعت للواجهة بس لما التفريغ ينجح،
     * ففي حالة الفشل — وهي الحالة اللي محتاجة التشخيص أصلاً — كانت
     * الشاشة بتخفي كل حاجة.)
     */
    data class OfflineDiagnostics(
        val engine: String,
        val vadSegments: Int = 0,
        val vadSpeechSeconds: Float = 0f,
        val vadEmptyFallback: Boolean = false,
        val audioRms: Float = 0f,
        val totalDurationSeconds: Float = 0f,
        val windowsTried: Int = 0,
        val usedFallback: Boolean = false,
        val fallbackReason: String? = null
    )

    /**
     * فشل تفريغ من غير نت شايل التشخيص معاه — الواجهة تبيّن التشخيص
     * حتى لما التفريغ يفشل. (Build 68)
     */
    class OfflineTranscriptionFailure(
        message: String,
        val diagnostics: OfflineDiagnostics
    ) : ProviderFailureException(message)

    /**
     * تفريغ ملف صوتي من غير نت — بيتقسّم لمقاطع 3 دقايق (عشان الذاكرة)،
     * وكل مقطع بيتقسّم لمقاطع كلام بالـ VAD وبيتفرّغ لوحده،
     * والنص بيتجمّع في الآخر. FastConformer أولاً، ولو ما اشتغلش
     * بنرجع لـ Whisper القديم لو ملفاته موجودة — والتبديل ده بيتسجّل
     * في النتيجة (مش بصمت) عشان الواجهة تبيّنه.
     */
    fun transcribeFile(file: File): OfflineTranscriptionResult {
        if (!isUsable()) throw ProviderFailureException("حزمة من غير نت مش متحمّلة — حمّلها من الإعدادات الأول.")
        val slices: List<File> = try {
            AudioUtils.splitAudioTrack(file, OFFLINE_SLICE_MS, cacheDir) ?: listOf(file)
        } catch (e: Exception) {
            listOf(file)
        }
        val out = StringBuilder()
        var recognizer: OfflineRecognizer? = null
        // (Build 66: أي محرك اشتغل فعلاً — بيتسجّل في النتيجة عشان الواجهة
        // تبيّنه، ولو FastConformer وقع وكمّلنا بـ Whisper يتسجّل التبديل
        // وسببه، مش يتبدّل بصمت زي قبل كده.)
        var engineUsed = "whisper"
        var usedFallback = false
        var fallbackReason: String? = null
        // (Build 67: تشخيص فلتر الكلام — بيتجمّع على كل المقاطع وبيترد
        // في النتيجة عشان الواجهة تبيّنه.)
        var totalVadSegments = 0
        var totalVadSpeechSec = 0f
        var vadEmptyFallback = false
        // (Build 68: تشخيص إضافي للخطأ — مستوى الصوت قبل التطبيع (عشان
        // نفرّق الصامت عن الواضح)، ومدة الصوت الكلية، وعدد النوافذ اللي
        // اتبعتت للموديل، وأول مقطعين (لرأي تاني من Whisper لو
        // FastConformer رجّع فاضي).)
        var totalRmsSumSq = 0.0
        var totalRmsCount = 0L
        var totalDurationSec = 0f
        var windowsTried = 0
        val firstSegments = ArrayList<FloatArray>()
        try {
            recognizer = try {
                if (fcReady()) {
                    engineUsed = "fastconformer"
                    newFastConformerRecognizer()
                } else {
                    // الحزمة القديمة بس (Whisper) — ده المحرك المتوقع هنا مش بديل.
                    newWhisperRecognizer()
                }
            } catch (e: Exception) {
                // FastConformer ما اشتغلش (مثلاً الملف مش متوافق مع النسخة دي)
                // — نرجع لـ Whisper القديم لو موجود، ونسجّل التبديل وسببه.
                if (fcReady() && whisperReady()) {
                    try {
                        engineUsed = "whisper"
                        usedFallback = true
                        fallbackReason = e.message?.takeIf { it.isNotBlank() }
                            ?: "تعذّر تشغيل FastConformer"
                        newWhisperRecognizer()
                    } catch (e2: Exception) {
                        throw ProviderFailureException("مش قادر أشغّل التفريغ من غير نت: ${e.message ?: ""}")
                    }
                } else {
                    throw ProviderFailureException("مش قادر أشغّل التفريغ من غير نت: ${e.message ?: ""}")
                }
            }
            val rec = recognizer
                ?: throw ProviderFailureException("مش قادر أشغّل التفريغ من غير نت.")
            for (slice in slices) {
                val decoded = try {
                    PcmDecode.decodeToMonoFloat(slice)
                } catch (e: ProviderFailureException) {
                    throw e
                } catch (e: Exception) {
                    throw ProviderFailureException("مش قادر أفك ترميز الملف ده من غير نت.")
                }
                if (decoded.samples.isEmpty()) continue
                // (Build 68: مستوى الصوت ومدة الملف بيتقاسوا قبل التطبيع،
                // عشان التشخيص يقول الصوت كان واطي ولا واضح فعلاً.)
                val resampled = resampleTo16k(decoded.samples, decoded.sampleRate)
                var sliceSumSq = 0.0
                for (s in resampled) sliceSumSq += (s * s).toDouble()
                totalRmsSumSq += sliceSumSq
                totalRmsCount += resampled.size
                totalDurationSec += decoded.samples.size.toFloat() / decoded.sampleRate.toFloat()
                val samples16k = normalizeLoudness(resampled)
                // (Build 67: إصلاح ثغرة "الفلتر مالقاش كلام" — لو الـ VAD شغال
                // بس رجّع قائمة فاضية (مفيش كلام)، بنعامله زي "مش متاح"
                // وبنفرّغ المقطع كله بنوافذ ثابتة، بدل ما النتيجة تطلع
                // فاضية من غير ما الموديل يشوف أي صوت أصلاً. ده كان سبب
                // رسالة "مفيش كلام واضح" على كل فيديو في Build 66.)
                val vadResult = vadSegments(samples16k)
                val rawSegments = if (vadResult.isNullOrEmpty()) {
                    if (vadResult != null) vadEmptyFallback = true
                    fixedWindows(samples16k, 16000)
                } else {
                    totalVadSegments += vadResult.size
                    totalVadSpeechSec += vadResult.sumOf { it.size.toDouble() / 16000.0 }.toFloat()
                    vadResult
                }
                // (Build 66: قصّ إجباري لأي مقطع أطول من 25 ثانية — الـ VAD
                // ممكن يرجّع كلام متواصل طويل، وFastConformer بيحب المقاطع القصيرة.)
                val segments = ArrayList<FloatArray>()
                val maxSegSamples = (VAD_MAX_SPEECH_SEC * 16000).toInt()
                for (seg in rawSegments) {
                    if (seg.size <= maxSegSamples) {
                        segments.add(seg)
                    } else {
                        var start = 0
                        while (start < seg.size) {
                            val end = minOf(start + maxSegSamples, seg.size)
                            segments.add(seg.copyOfRange(start, end))
                            start = end
                        }
                    }
                }
                for (segment in segments) {
                    if (segment.isEmpty()) continue
                    windowsTried++
                    // (Build 68: أول مقطعين بيتخزّنوا لرأي تاني من Whisper
                    // لو FastConformer رجّع فاضي على كل النوافذ.)
                    if (firstSegments.size < 2) firstSegments.add(segment.copyOf())
                    val stream = rec.createStream()
                    try {
                        stream.acceptWaveform(segment, 16000)
                        rec.decode(stream)
                        val text = rec.getResult(stream).text.trim()
                        if (text.isNotBlank()) {
                            if (out.isNotEmpty()) out.append(" ")
                            out.append(text)
                        }
                    } finally {
                        try { stream.release() } catch (ignored: Exception) { }
                    }
                }
            }
        } finally {
            try { recognizer?.release() } catch (ignored: Exception) { }
            for (slice in slices) {
                if (slice != file) {
                    try { slice.delete() } catch (ignored: Exception) { }
                }
            }
        }
        // (Build 67: نتيجة فاضية من غير نت عمرها ما تتعرض كنجاح — لو النص
        // لسه فاضي بعد ما جرّبنا النوافذ الثابتة، بنرجّع خطأ حقيقي بدل
        // رسالة "مفيش كلام واضح" اللي كانت بتخفي إن مفيش حاجة اتلقطت.)
        // (Build 68: الخطأ ده بقى شايل التشخيص معاه، وبيفرّق بين "الملف
        // شبه صامت" و"الموديل ما لقطش كلام رغم إن الصوت واضح" — فالرسالة
        // متقولش "جرّب فيديو صوته أعلى" لما الصوت واضح أصلاً. وقبل
        // الاستسلام بناخد رأي تاني من Whisper على أول مقطعين.)
        val finalText = out.toString().trim()
        val audioRms = if (totalRmsCount > 0) kotlin.math.sqrt(totalRmsSumSq / totalRmsCount).toFloat() else 0f
        val diag = OfflineDiagnostics(
            engine = engineUsed,
            vadSegments = totalVadSegments,
            vadSpeechSeconds = totalVadSpeechSec,
            vadEmptyFallback = vadEmptyFallback,
            audioRms = audioRms,
            totalDurationSeconds = totalDurationSec,
            windowsTried = windowsTried,
            usedFallback = usedFallback,
            fallbackReason = fallbackReason
        )
        if (finalText.isBlank()) {
            if (engineUsed == "fastconformer" && whisperReady() && firstSegments.isNotEmpty()) {
                val whisperText = tryWhisperSecondOpinion(firstSegments)
                if (whisperText.isNotBlank()) {
                    return OfflineTranscriptionResult(
                        text = whisperText,
                        engine = "whisper",
                        usedFallback = true,
                        fallbackReason = "FastConformer رجّع نص فاضي — جرّبنا Whisper الاحتياطي",
                        vadSegments = totalVadSegments,
                        vadSpeechSeconds = totalVadSpeechSec,
                        vadEmptyFallback = vadEmptyFallback,
                        audioRms = audioRms,
                        totalDurationSeconds = totalDurationSec,
                        windowsTried = windowsTried
                    )
                }
            }
            if (audioRms < 0.001f) {
                throw OfflineTranscriptionFailure(
                    "الملف شبه صامت — مفيش صوت اتلقط منه أصلاً",
                    diag
                )
            } else {
                throw OfflineTranscriptionFailure(
                    "FastConformer ما لقطش كلام من الملف ده رغم إن صوته واضح — دي مشكلة في الموديل مش في صوتك. جرّب التفريغ أونلاين لما النت يرجع.",
                    diag
                )
            }
        }
        return OfflineTranscriptionResult(
            text = finalText,
            engine = engineUsed,
            usedFallback = usedFallback,
            fallbackReason = fallbackReason,
            vadSegments = totalVadSegments,
            vadSpeechSeconds = totalVadSpeechSec,
            vadEmptyFallback = vadEmptyFallback,
            audioRms = audioRms,
            totalDurationSeconds = totalDurationSec,
            windowsTried = windowsTried
        )
    }

    /**
     * رأي تاني من Whisper base على أول مقطعين — بيتنده بس لما FastConformer
     * يرجّع نص فاضي على كل النوافذ. Whisper أبطأ بس بيرجّع نص ملخبط بدل
     * الفاضي، وده على الأقل يثبت إن فيه صوت. بيرجّع "" لو Whisper نفسه
     * ما اشتغلش أو رجّع فاضي. (Build 68)
     */
    private fun tryWhisperSecondOpinion(segments: List<FloatArray>): String {
        val rec = try {
            newWhisperRecognizer()
        } catch (e: Exception) {
            return ""
        }
        return try {
            val out = StringBuilder()
            for (segment in segments) {
                if (segment.isEmpty()) continue
                val stream = rec.createStream()
                try {
                    stream.acceptWaveform(segment, 16000)
                    rec.decode(stream)
                    val t = rec.getResult(stream).text.trim()
                    if (t.isNotBlank()) {
                        if (out.isNotEmpty()) out.append(" ")
                        out.append(t)
                    }
                } finally {
                    try { stream.release() } catch (ignored: Exception) { }
                }
            }
            out.toString().trim()
        } catch (e: Exception) {
            ""
        } finally {
            try { rec.release() } catch (ignored: Exception) { }
        }
    }

    // ---------------- الصوت من غير نت ----------------

    private fun newTts(): OfflineTts {
        val modelFile = piperModelFile()
            ?: throw ProviderFailureException("حزمة من غير نت مش متحمّلة — حمّلها من الإعدادات الأول.")
        val modelDir = modelFile.parentFile
            ?: throw ProviderFailureException("حزمة من غير نت مش متحمّلة — حمّلها من الإعدادات الأول.")
        val config = OfflineTtsConfig(
            model = OfflineTtsModelConfig(
                vits = OfflineTtsVitsModelConfig(
                    model = modelFile.absolutePath,
                    tokens = File(modelDir, "tokens.txt").absolutePath,
                    dataDir = File(modelDir, "espeak-ng-data").absolutePath
                ),
                numThreads = 2,
                debug = false,
                provider = "cpu"
            ),
            maxNumSentences = 100
        )
        return OfflineTts(config = config)
    }

    /**
     * توليد صوت لمقطع نصي من غير نت — بيرجّع PCM خام 24kHz زي باقي المزودين
     * (صوت Piper الأصلي 22050Hz فبيتحوّل لـ 24kHz هنا).
     *
     * (Build 66 — إصلاح جودة ميرو الحقيقي، بعد ما اتقاس على الجملة الثابتة
     * «أهلاً، ده صوت من غير نت…»: النسخة القديمة كانت توليد واحد بسرعة 1.0
     * على النص الخام — 0 وقفات ≥0.2 ثانية ونفَس واحد متواصل. النسخة دي:
     * النص بيتجهّز الأول (مصري → فصحى + ترقيم نهاية الجملة) وبيتقسّم جمل
     * قصيرة (120 حرف كحد أقصى حتى لو مفيش ترقيم)، كل جملة بتتولد بسرعة
     * 0.85، وبين كل جملتين 400 مللي صمت حقيقي في الـ PCM.)
     */
    fun speak(chunk: String): ByteArray {
        if (!piperReady()) throw ProviderFailureException("حزمة من غير نت مش متحمّلة — حمّلها من الإعدادات الأول.")
        val sentences = OfflineTextPrep.prepareSentences(chunk)
        if (sentences.isEmpty()) throw ProviderFailureException("مفيش نص — اكتب نص أولاً.")
        var tts: OfflineTts? = null
        try {
            tts = try {
                newTts()
            } catch (e: Exception) {
                throw ProviderFailureException("مش قادر أشغّل الصوت من غير نت: ${e.message ?: ""}")
            }
            val engine = tts
                ?: throw ProviderFailureException("مش قادر أشغّل الصوت من غير نت.")
            val parts = ArrayList<FloatArray>()
            var sampleRate = 0
            for (sentence in sentences) {
                val audio = try {
                    engine.generate(sentence, sid = 0, speed = OFFLINE_TTS_SPEED)
                } catch (e: Exception) {
                    throw ProviderFailureException("الصوت من غير نت مقدرش ينطق المقطع ده.")
                }
                if (audio.samples.isEmpty()) continue
                sampleRate = audio.sampleRate
                parts.add(audio.samples)
            }
            if (parts.isEmpty()) throw ProviderFailureException("الصوت من غير نت رجّع صوت فاضي.")
            // تجميع الجمل مع صمت حقيقي بين كل جملتين (صفر = صمت في الـ PCM).
            val gapSamples = (sampleRate * OFFLINE_SENTENCE_GAP_MS / 1000)
            val total = parts.sumOf { it.size } + gapSamples * (parts.size - 1)
            val combined = FloatArray(total)
            var pos = 0
            for ((i, part) in parts.withIndex()) {
                part.copyInto(combined, pos)
                pos += part.size
                if (i < parts.size - 1) pos += gapSamples
            }
            val shorts = ShortArray(combined.size) { i ->
                (combined[i] * 32767f).toInt().coerceIn(-32768, 32767).toShort()
            }
            return AudioUtils.resamplePcm16MonoTo24k(shorts, sampleRate)
        } finally {
            try { tts?.release() } catch (ignored: Exception) { }
        }
    }
}
