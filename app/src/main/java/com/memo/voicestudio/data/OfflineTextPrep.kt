package com.memo.voicestudio.data

/**
 * تجهيز النص قبل الصوت من غير نت (Build 66 — إصلاح حقيقي لجودة ميرو):
 *
 * مشكلة ميرو إن الموديل اتدرّب من غير علامات ترقيم — الترقيم بيتشال قبل
 * التوليد ومفيش رمز وقفة بيتبعت، فبيقرأ من غير أي وقفة. وكمان espeak-ng
 * بيخمّن التشكيل والحروف غلط للكلمات المصرية (عايز / كده / دلوقتي)
 * لأنها مش فصحى أصلاً. فالحل هنا من 3 حتت، قبل ما النص يوصل لـ Piper:
 *
 * 1) تطبيع: تحويل كلمات مصرية شائعة لفصحى بنفس المعنى (قائمة صغيرة
 *    وآمنة بس — كلمات معناها واضح في كل السياقات، ومفيش تحويل ممكن
 *    يغيّر المعنى)، وإرجاع نقطة نهاية الجملة لو مش موجودة.
 * 2) تقسيم لجمل قصيرة (حد أقصى 120 حرف للجملة) حتى لو النص الأصلي
 *    مفيهوش ترقيم خالص — عشان ميرو يتولد جملة جملة، وبين كل جملتين
 *    يتحط صمت حقيقي.
 * 3) السرعة والوقفات بيتطبقوا في OfflinePack.speak (0.85 + 400 مللي صمت
 *    بين الجمل) — مش هنا.
 *
 * دوال نقية من غير أي حالة — بتتختبر لوحدها من غير أندرويد.
 */
object OfflineTextPrep {

    /** أقصى طول لجملة واحدة قبل ما تتقصّب — ميرو بيقرأ الجملة الطويلة من غير وقفات. */
    const val MAX_SENTENCE_CHARS = 120

    /** كلمات مصرية شائعة → فصحى بنفس المعنى بالظبط.
     *  القاعدة: الكلمة تتحوّل بس لو معناها واحد في كل السياقات تقريبًا.
     *  كلمات زي "يعني" و"بقى" و"لسه" و"عشان" و"كويس" متسابة عمدًا —
     *  معناها بيتغيّر حسب السياق فالتحويل ممكن يبوّظ المعنى. */
    val DIALECT_MAP: Map<String, String> = mapOf(
        "ده" to "هذا",
        "دي" to "هذه",
        "دول" to "هؤلاء",
        "كده" to "هكذا",
        "كدا" to "هكذا",
        "عايز" to "أريد",
        "عايزة" to "أريد",
        "عايزه" to "أريده",
        "عاوز" to "أريد",
        "عاوزة" to "أريد",
        "دلوقتي" to "الآن",
        "دلوقت" to "الآن",
        "ازاي" to "كيف",
        "ليه" to "لماذا",
        "فين" to "أين",
        "امتى" to "متى",
        "كمان" to "أيضًا",
        "برضه" to "أيضًا",
        "برضو" to "أيضًا",
        "اوي" to "جدًا",
        "أوي" to "جدًا"
    )

    private val SENTENCE_END = setOf('.', '!', '؟', '…')
    private val PUNCT_CHARS = ".,!؟،؛:…"

    /**
     * تطبيع نص: تحويل الكلمات المصرية للفصحى + إرجاع نقطة نهاية الجملة
     * لو الجملة خلصت من غير علامة ترقيم. التشكيل (لو موجود من Gemini)
     * بيفضل زي ما هو — التحويل بيبدّل الكلمة المطابقة بس.
     */
    fun normalize(text: String): String {
        val words = text.split(Regex("\\s+")).filter { it.isNotBlank() }
        val out = words.map { word ->
            val start = word.indexOfFirst { !PUNCT_CHARS.contains(it) }
            if (start < 0) {
                word // ترقيم بس من غير حروف — يتساب زي ما هو.
            } else {
                val end = word.indexOfLast { !PUNCT_CHARS.contains(it) }
                val leading = word.substring(0, start)
                val trailing = word.substring(end + 1)
                val core = word.substring(start, end + 1)
                val mapped = DIALECT_MAP[core] ?: core
                leading + mapped + trailing
            }
        }
        var result = out.joinToString(" ")
        if (result.isNotBlank() && result.last() !in SENTENCE_END && result.last() !in PUNCT_CHARS) {
            result += "."
        }
        return result
    }

    /**
     * تقسيم نص مطبّع لجمل قصيرة (120 حرف كحد أقصى للجملة) حتى لو مفيش
     * ترقيم: الأول على علامات نهاية الجملة، وبعدين على الفواصل لو الجملة
     * لسه طويلة، وبعدين قصّ إجباري على حدود الكلمات.
     */
    fun splitSentences(text: String, maxChars: Int = MAX_SENTENCE_CHARS): List<String> {
        val cleaned = text.replace("\r\n", "\n").trim()
        if (cleaned.isEmpty()) return emptyList()
        val pieces = cleaned.split(Regex("(?<=[.!؟…])\\s+")).filter { it.isNotBlank() }
        val out = ArrayList<String>()
        for (piece in pieces) {
            if (piece.length <= maxChars) {
                out.add(piece.trim())
                continue
            }
            val subs = piece.split(Regex("(?<=[،؛,;:])\\s+")).filter { it.isNotBlank() }
            for (sub in subs) {
                if (sub.length <= maxChars) {
                    out.add(sub.trim())
                    continue
                }
                // قصّ إجباري على حدود الكلمات.
                val cur = StringBuilder()
                for (word in sub.split(Regex("\\s+")).filter { it.isNotBlank() }) {
                    if (cur.isNotEmpty() && cur.length + word.length + 1 > maxChars) {
                        out.add(cur.toString().trim())
                        cur.clear()
                    }
                    if (cur.isNotEmpty()) cur.append(" ")
                    cur.append(word)
                }
                if (cur.isNotEmpty()) out.add(cur.toString().trim())
            }
        }
        return out.ifEmpty { listOf(cleaned) }
    }

    /** النص الكامل جاهز لميرو: تطبيع + تقسيم جمل قصيرة. */
    fun prepareSentences(text: String): List<String> = splitSentences(normalize(text))
}
