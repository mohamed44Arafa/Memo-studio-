package com.memo.voicestudio.data

import android.content.Context
import com.k2fsa.sherpa.onnx.OfflineModelConfig
import com.k2fsa.sherpa.onnx.OfflineRecognizer
import com.k2fsa.sherpa.onnx.OfflineRecognizerConfig
import com.k2fsa.sherpa.onnx.OfflineTts
import com.k2fsa.sherpa.onnx.OfflineTtsConfig
import com.k2fsa.sherpa.onnx.OfflineTtsModelConfig
import com.k2fsa.sherpa.onnx.OfflineTtsVitsModelConfig
import com.k2fsa.sherpa.onnx.OfflineWhisperModelConfig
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
 * حزمة "من غير نت" (Build 60 — sherpa-onnx، Apache-2.0):
 * تفريغ وصوت عربي بيشتغلوا على الموبايل نفسه من غير إنترنت ومن غير ليمت يومي،
 * بعد ما الموديلات تتحمّل مرة واحدة من الإعدادات.
 *
 * - التفريغ: Whisper base متعدد اللغات (int8) — بيفهم العربي (فصحى ومصري
 *   كـ "ar")، بس دقته أقل من Gemini/Groq، والمقاطع الطويلة بتاخد وقت على الموبايل.
 * - الصوت: Piper بصوت ar_JO-kareem-medium — عربي فصحى بلكنة أردنية،
 *   مش مصري. بيتقال كده في الواجهة صراحة.
 *
 * الموديلات بتتحمّل من مصادرها الرسمية المجانية:
 * - Whisper base من HuggingFace (csukuangfj/sherpa-onnx-whisper-base)
 * - Piper من إصدارات sherpa-onnx على GitHub (tts-models)
 * وبتتخزن في filesDir/offline-pack (بتفضل بعد تحديث التطبيق).
 */
class OfflinePack(context: Context, private val http: OkHttpClient) {

    companion object {
        const val WHISPER_ENCODER_URL =
            "https://huggingface.co/csukuangfj/sherpa-onnx-whisper-base/resolve/main/base-encoder.int8.onnx"
        const val WHISPER_DECODER_URL =
            "https://huggingface.co/csukuangfj/sherpa-onnx-whisper-base/resolve/main/base-decoder.int8.onnx"
        const val WHISPER_TOKENS_URL =
            "https://huggingface.co/csukuangfj/sherpa-onnx-whisper-base/resolve/main/base-tokens.txt"
        const val PIPER_TAR_URL =
            "https://github.com/k2-fsa/sherpa-onnx/releases/download/tts-models/vits-piper-ar_JO-kareem-medium.tar.bz2"

        // الأحجام المتوقعة (بايت) — للتحقق إن الملف اتحمّل كامل مش ناقص.
        const val WHISPER_ENCODER_BYTES = 29_120_534L
        const val WHISPER_DECODER_BYTES = 130_672_026L
        const val WHISPER_TOKENS_BYTES = 816_730L
        const val PIPER_TAR_BYTES = 67_177_830L

        /** إجمالي التحميل مرة واحدة (تقريبي). */
        const val TOTAL_BYTES = WHISPER_ENCODER_BYTES + WHISPER_DECODER_BYTES +
            WHISPER_TOKENS_BYTES + PIPER_TAR_BYTES

        const val PIPER_ONNX_NAME = "ar_JO-kareem-medium.onnx"

        /** المقطع الواحد للتفريغ من غير نت — أطول من كده الذاكرة بتتقل على الموبايل. */
        const val OFFLINE_SLICE_MS = 3L * 60L * 1000L
    }

    private val baseDir = File(context.filesDir, "offline-pack")
    private val whisperDir = File(baseDir, "whisper")
    private val piperDir = File(baseDir, "piper")
    private val cacheDir = context.cacheDir

    private fun fileOk(file: File, minBytes: Long): Boolean =
        file.isFile && file.length() >= minBytes

    private fun piperModelDir(): File? {
        if (!piperDir.isDirectory) return null
        // الملف بيتفك في مجلد vits-piper-ar_JO-kareem-medium — ندوّر عليه بدل ما نفترض اسمه.
        val found = piperDir.walkTopDown()
            .firstOrNull { it.isFile && it.name == PIPER_ONNX_NAME }?.parentFile
        return found
    }

    /** الحزمة جاهزة للاستخدام من غير نت (كل الملفات موجودة وكاملة). */
    fun isDownloaded(): Boolean {
        if (!fileOk(File(whisperDir, "base-encoder.int8.onnx"), WHISPER_ENCODER_BYTES)) return false
        if (!fileOk(File(whisperDir, "base-decoder.int8.onnx"), WHISPER_DECODER_BYTES)) return false
        if (!fileOk(File(whisperDir, "base-tokens.txt"), WHISPER_TOKENS_BYTES / 2)) return false
        val modelDir = piperModelDir() ?: return false
        if (!fileOk(File(modelDir, PIPER_ONNX_NAME), 40_000_000L)) return false
        if (!File(modelDir, "tokens.txt").isFile) return false
        val espeak = File(modelDir, "espeak-ng-data")
        if (!espeak.isDirectory || (espeak.listFiles()?.isEmpty() != false)) return false
        return true
    }

    /** حجم اللي اتحمّل فعلاً (للتقدم) — مجموع أحجام الملفات النهائية الموجودة. */
    fun downloadedBytes(): Long {
        var total = 0L
        for (f in listOf(
            File(whisperDir, "base-encoder.int8.onnx"),
            File(whisperDir, "base-decoder.int8.onnx"),
            File(whisperDir, "base-tokens.txt")
        )) if (f.isFile) total += f.length()
        val tar = File(baseDir, "piper.tar.bz2")
        if (tar.isFile) total += tar.length()
        val modelDir = piperModelDir()
        if (modelDir != null) {
            // بعد الفك، نحسب التار كامل (اتحمّل واتفك).
            total += PIPER_TAR_BYTES
        }
        return total.coerceAtMost(TOTAL_BYTES)
    }

    /**
     * تحميل الموديلات مرة واحدة (مع استكمال لو التحميل وقف في النص).
     * onProgress(downloadedBytes, totalBytes, currentFileName) — بتتنده من ثريد الشبكة.
     * الإلغاء (من زر الإيقاف) بيوقف التحميل فورًا والملفات الناقصة بتتكمل بعدين.
     */
    suspend fun download(onProgress: (downloaded: Long, total: Long, file: String) -> Unit) {
        withContext(Dispatchers.IO) {
            whisperDir.mkdirs()
            piperDir.mkdirs()
            var done = downloadedBytes()
            onProgress(done, TOTAL_BYTES, "")
            val jobs = listOf(
                Triple(WHISPER_ENCODER_URL, File(whisperDir, "base-encoder.int8.onnx"), WHISPER_ENCODER_BYTES),
                Triple(WHISPER_DECODER_URL, File(whisperDir, "base-decoder.int8.onnx"), WHISPER_DECODER_BYTES),
                Triple(WHISPER_TOKENS_URL, File(whisperDir, "base-tokens.txt"), WHISPER_TOKENS_BYTES)
            )
            for ((url, dest, expected) in jobs) {
                done += downloadFile(url, dest, expected) { chunk ->
                    onProgress(done + chunk, TOTAL_BYTES, dest.name)
                }
                onProgress(done, TOTAL_BYTES, dest.name)
            }
            // صوت Piper: ملف مضغوط tar.bz2 بيتفك بعد التحميل (جواه الموديل + tokens + espeak-ng-data).
            val tarFile = File(baseDir, "piper.tar.bz2")
            if (piperModelDir() == null) {
                done += downloadFile(PIPER_TAR_URL, tarFile, PIPER_TAR_BYTES) { chunk ->
                    onProgress(done + chunk, TOTAL_BYTES, "صوت Piper")
                }
                onProgress(done, TOTAL_BYTES, "صوت Piper")
                extractPiperTar(tarFile)
                try { tarFile.delete() } catch (ignored: Exception) { }
            }
            onProgress(TOTAL_BYTES, TOTAL_BYTES, "")
            if (!isDownloaded()) {
                throw ProviderFailureException("التحميل خلص بس في ملفات ناقصة — جرّب تاني.")
            }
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

    private fun extractPiperTar(tarFile: File) {
        try {
            TarArchiveInputStream(BZip2CompressorInputStream(BufferedInputStream(FileInputStream(tarFile)))).use { tar ->
                var entry = tar.nextTarEntry
                while (entry != null) {
                    // أمان: أي مسار فيه ".." يتساب (ملفات مضغوطة خبيثة ممكن تطلع برّه المجلد).
                    val name = entry.name.replace("..", "")
                    val out = File(piperDir, name)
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

    private fun newRecognizer(): OfflineRecognizer {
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

    /**
     * تفريغ ملف صوتي من غير نت — بيتقسّم لمقاطع 3 دقايق (عشان الذاكرة)،
     * وكل مقطع بيتفرّغ لوحده والنص بيتجمّع في الآخر.
     */
    fun transcribeFile(file: File): String {
        if (!isDownloaded()) throw ProviderFailureException("حزمة من غير نت مش متحمّلة — حمّلها من الإعدادات الأول.")
        val slices: List<File> = try {
            AudioUtils.splitAudioTrack(file, OFFLINE_SLICE_MS, cacheDir) ?: listOf(file)
        } catch (e: Exception) {
            listOf(file)
        }
        val out = StringBuilder()
        var recognizer: OfflineRecognizer? = null
        try {
            recognizer = try {
                newRecognizer()
            } catch (e: Exception) {
                throw ProviderFailureException("مش قادر أشغّل التفريغ من غير نت: ${e.message ?: ""}")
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
                val stream = rec.createStream()
                try {
                    stream.acceptWaveform(decoded.samples, decoded.sampleRate)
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
        } finally {
            try { recognizer?.release() } catch (ignored: Exception) { }
            for (slice in slices) {
                if (slice != file) {
                    try { slice.delete() } catch (ignored: Exception) { }
                }
            }
        }
        return out.toString().trim()
    }

    // ---------------- الصوت من غير نت ----------------

    private fun newTts(): OfflineTts {
        val modelDir = piperModelDir()
            ?: throw ProviderFailureException("حزمة من غير نت مش متحمّلة — حمّلها من الإعدادات الأول.")
        val config = OfflineTtsConfig(
            model = OfflineTtsModelConfig(
                vits = OfflineTtsVitsModelConfig(
                    model = File(modelDir, PIPER_ONNX_NAME).absolutePath,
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
     */
    fun speak(chunk: String): ByteArray {
        if (!isDownloaded()) throw ProviderFailureException("حزمة من غير نت مش متحمّلة — حمّلها من الإعدادات الأول.")
        var tts: OfflineTts? = null
        try {
            tts = try {
                newTts()
            } catch (e: Exception) {
                throw ProviderFailureException("مش قادر أشغّل الصوت من غير نت: ${e.message ?: ""}")
            }
            val engine = tts
                ?: throw ProviderFailureException("مش قادر أشغّل الصوت من غير نت.")
            val audio = try {
                engine.generate(chunk, sid = 0, speed = 1.0f)
            } catch (e: Exception) {
                throw ProviderFailureException("الصوت من غير نت مقدرش ينطق المقطع ده.")
            }
            if (audio.samples.isEmpty()) throw ProviderFailureException("الصوت من غير نت رجّع صوت فاضي.")
            val shorts = ShortArray(audio.samples.size) { i ->
                (audio.samples[i] * 32767f).toInt().coerceIn(-32768, 32767).toShort()
            }
            return AudioUtils.resamplePcm16MonoTo24k(shorts, audio.sampleRate)
        } finally {
            try { tts?.release() } catch (ignored: Exception) { }
        }
    }
}
