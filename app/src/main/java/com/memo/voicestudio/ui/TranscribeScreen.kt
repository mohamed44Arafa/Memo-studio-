package com.memo.voicestudio.ui

import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.net.Uri
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Button
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.foundation.layout.width
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.memo.voicestudio.data.AudioUtils
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

@Composable
fun TranscribeScreen(viewModel: MainViewModel, onGoToSpeak: () -> Unit) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val scroll = rememberScrollState()

    var pickError by remember { mutableStateOf("") }
    var linkText by remember { mutableStateOf("") }
    /** تأكيد مسح التفريغ المحفوظ («امسح؟» — تأكيد من خطوتين). (Build 57) */
    var confirmDeleteTranscription by remember { mutableStateOf(false) }

    // (Build 65: حدّث حالة النت لما الشاشة تتفتح — للّافتة «مفيش نت».)
    LaunchedEffect(Unit) { viewModel.refreshConnectivity() }

    fun handlePicked(uri: Uri?, defaultName: String) {
        if (uri == null) return
        pickError = ""
        scope.launch(Dispatchers.IO) {
            val name = AudioUtils.displayNameOf(context, uri) ?: defaultName
            val file = AudioUtils.uriToTempFile(context, uri, name)
            if (file == null) {
                withContext(Dispatchers.Main) {
                    pickError = "مش قادر أفتح الملف ده — جرّب ملف تاني"
                }
                return@launch
            }
            val mime = AudioUtils.mimeTypeFor(name)
            withContext(Dispatchers.Main) {
                viewModel.transcribe(file, mime)
            }
        }
    }

    val pickVideo = rememberLauncherForActivityResult(
        ActivityResultContracts.GetContent()
    ) { uri -> handlePicked(uri, "video.mp4") }

    val pickAudio = rememberLauncherForActivityResult(
        ActivityResultContracts.GetContent()
    ) { uri -> handlePicked(uri, "audio.mp3") }

    Column(
        modifier = Modifier
            .fillMaxSize()
            .verticalScroll(scroll)
            .padding(20.dp),
        verticalArrangement = Arrangement.Top
    ) {
        Text("تفريغ الفيديو والصوت", fontSize = 24.sp, fontWeight = FontWeight.Bold)
        Spacer(Modifier.height(8.dp))
        // (Build 65: لافتة واضحة لما النت يقطع — الحزمة من غير نت هي اللي هتفرّغ.)
        if (!viewModel.isOnline) {
            Text(
                if (viewModel.isOfflinePackReady()) "📶 مفيش نت — هنستخدم الحزمة من غير نت"
                else "📶 مفيش نت — وحزمة «من غير نت» مش متحمّلة، فالتفريغ مش هيشتغل لحد ما النت يرجع",
                fontSize = 16.sp, fontWeight = FontWeight.Bold
            )
            Spacer(Modifier.height(8.dp))
        }
        Text(
            "اختار فيديو أو ملف صوتي، والتطبيق يحوّله لنص عربي دقيق باستخدام Gemini. الملف بيترفع على سيرفر Google للتفريغ بس.",
            fontSize = 16.sp
        )
        Spacer(Modifier.height(8.dp))
        Text("المزود: ${viewModel.transProviderLabel()}", fontSize = 16.sp)
        Spacer(Modifier.height(20.dp))

        Button(
            onClick = { pickVideo.launch("video/*") },
            enabled = !viewModel.isTranscribing,
            modifier = Modifier.fillMaxWidth().height(56.dp)
        ) { Text("🎥  اختار فيديو", fontSize = 18.sp) }

        Spacer(Modifier.height(12.dp))

        Button(
            onClick = { pickAudio.launch("audio/*") },
            enabled = !viewModel.isTranscribing,
            modifier = Modifier.fillMaxWidth().height(56.dp)
        ) { Text("🎵  اختار ملف صوتي", fontSize = 18.sp) }

        Spacer(Modifier.height(20.dp))
        Text("أو من لينك يوتيوب:", fontSize = 18.sp, fontWeight = FontWeight.Bold)
        Spacer(Modifier.height(8.dp))
        Text(
            "الصق لينك فيديو يوتيوب، والتطبيق يجيب نص الفيديو من الكابشن من غير ما تحمّل الفيديو. (لو مفيهوش كابشن، التطبيق هيسمّعه بـ Gemini — لازم الفيديو يكون عام).",
            fontSize = 16.sp
        )
        Spacer(Modifier.height(8.dp))
        OutlinedTextField(
            value = linkText,
            onValueChange = { linkText = it },
            label = { Text("لينك فيديو يوتيوب") },
            singleLine = true,
            enabled = !viewModel.isTranscribing,
            modifier = Modifier.fillMaxWidth()
        )
        Spacer(Modifier.height(12.dp))
        Button(
            onClick = { viewModel.transcribeFromLink(linkText.trim()) },
            enabled = !viewModel.isTranscribing && linkText.isNotBlank(),
            modifier = Modifier.fillMaxWidth().height(56.dp)
        ) { Text("🔗  جيب النص من اللينك", fontSize = 18.sp) }

        if (viewModel.transFileName.isNotBlank()) {
            Spacer(Modifier.height(16.dp))
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                Text(
                    "الملف: ${viewModel.transFileName}",
                    fontSize = 16.sp,
                    modifier = Modifier.weight(1f)
                )
                OutlinedButton(
                    onClick = {
                        if (AudioUtils.mimeTypeFor(viewModel.transFileName).startsWith("video/")) {
                            pickVideo.launch("video/*")
                        } else {
                            pickAudio.launch("audio/*")
                        }
                    },
                    enabled = !viewModel.isTranscribing
                ) { Text("تغيير الملف ↻", fontSize = 14.sp) }
            }
        }

        if (pickError.isNotBlank()) {
            Spacer(Modifier.height(16.dp))
            Text(pickError, fontSize = 16.sp)
        }

        if (viewModel.isTranscribing) {
            Spacer(Modifier.height(16.dp))
            Row(verticalAlignment = Alignment.CenterVertically) {
                CircularProgressIndicator()
                Spacer(Modifier.width(12.dp))
                Text("جارٍ التفريغ…", fontSize = 16.sp)
            }
            if (viewModel.transSegmentTotal > 1) {
                Spacer(Modifier.height(12.dp))
                LinearProgressIndicator(
                    progress = {
                        (viewModel.transSegmentCurrent - 1).coerceAtLeast(0).toFloat() /
                            viewModel.transSegmentTotal
                    },
                    modifier = Modifier.fillMaxWidth()
                )
                Spacer(Modifier.height(8.dp))
                Text(
                    "الجزء ${viewModel.transSegmentCurrent} من ${viewModel.transSegmentTotal}",
                    fontSize = 16.sp
                )
            }
            Spacer(Modifier.height(8.dp))
            Text(
                "التفريغ شغال في الخلفية — تقدر تخرج من التطبيق وهيكمّل، وهتلاقي إشعار بالتقدم.",
                fontSize = 16.sp
            )
            Spacer(Modifier.height(12.dp))
            OutlinedButton(
                onClick = { viewModel.cancelCurrentJob() },
                modifier = Modifier.fillMaxWidth().height(52.dp)
            ) { Text("إيقاف ✕", fontSize = 16.sp) }
        }

        if (!viewModel.isTranscribing && viewModel.canRetryTranscription()) {
            Spacer(Modifier.height(16.dp))
            OutlinedButton(
                onClick = { viewModel.retryTranscription() },
                modifier = Modifier.fillMaxWidth().height(52.dp)
            ) { Text("إعادة التفريغ ↻", fontSize = 16.sp) }
        }

        if (viewModel.transStatus.isNotBlank()) {
            Spacer(Modifier.height(16.dp))
            Text(viewModel.transStatus, fontSize = 16.sp)
        }

        // (Build 66: المحرك اللي فرّغ فعلاً من غير نت — FastConformer أو Whisper —
        // وتنبيه واضح لو FastConformer وقع وكمّلنا بالبديل، بدل التبديل الصامت.)
        if (viewModel.transOfflineEngine.isNotBlank()) {
            Spacer(Modifier.height(8.dp))
            Text(
                "المحرّك: ${if (viewModel.transOfflineEngine == "fastconformer") "FastConformer" else "Whisper"}",
                fontSize = 16.sp
            )
            // (Build 67: تشخيص فلتر الكلام — عدد مقاطع الكلام اللي الفلتر
            // لقاها ومدة الكلام، عشان لو النتيجة فاضية نعرف الفلتر لقى إيه.)
            Spacer(Modifier.height(4.dp))
            Text(
                "مقاطع الكلام: ${viewModel.transOfflineVadSegments} • مدة الكلام: ${"%.1f".format(viewModel.transOfflineVadSpeechSeconds)} ث",
                fontSize = 16.sp
            )
            // (Build 68: باقي التشخيص — مستوى الصوت ومدة الملف وعدد النوافذ
            // اللي اتبعتت للموديل — بيتبيّن حتى لما التفريغ يفشل، عشان
            // نعرف الموديل شاف الصوت ولا لأ.)
            Spacer(Modifier.height(4.dp))
            Text(
                "مستوى الصوت: ${"%.3f".format(viewModel.transOfflineAudioRms)} • مدة الملف: ${"%.1f".format(viewModel.transOfflineDurationSeconds)} ث • نوافذ جرّبناها: ${viewModel.transOfflineWindowsTried}",
                fontSize = 16.sp
            )
            if (viewModel.transOfflineVadEmptyFallback) {
                Spacer(Modifier.height(4.dp))
                Text(
                    "⚠️ الفلتر مالقاش كلام واضح — فرّغنا الفيديو كله من غير فلتر.",
                    fontSize = 16.sp, fontWeight = FontWeight.Bold
                )
            }
        }
        if (viewModel.transOfflineFallbackNotice != null) {
            Spacer(Modifier.height(8.dp))
            Text(
                viewModel.transOfflineFallbackNotice!!,
                fontSize = 16.sp, fontWeight = FontWeight.Bold
            )
        }

        if (viewModel.transResult.isNotBlank()) {
            Spacer(Modifier.height(16.dp))
            Text("النص:", fontSize = 18.sp, fontWeight = FontWeight.Bold)
            Spacer(Modifier.height(8.dp))
            Text(viewModel.transResult, fontSize = 16.sp)
            Spacer(Modifier.height(20.dp))
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                OutlinedButton(
                    onClick = {
                        val cm = context.getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager
                        cm.setPrimaryClip(
                            ClipData.newPlainText("تفريغ", viewModel.transResult)
                        )
                    },
                    modifier = Modifier.weight(1f).height(52.dp)
                ) { Text("نسخ النص", fontSize = 16.sp) }
                OutlinedButton(
                    onClick = {
                        val msg = viewModel.saveTextFile(
                            context,
                            viewModel.transResult,
                            "transcription_${System.currentTimeMillis()}.txt"
                        )
                        viewModel.setStatusMessage(msg)
                    },
                    modifier = Modifier.weight(1f).height(52.dp)
                ) { Text("حفظ TXT", fontSize = 16.sp) }
            }
            Spacer(Modifier.height(12.dp))
            OutlinedButton(
                onClick = { viewModel.toggleSaveTranscription() },
                modifier = Modifier.fillMaxWidth().height(52.dp)
            ) { Text(if (viewModel.isTranscriptionSaved) "✔ محفوظ في التطبيق" else "💾 حفظ في التطبيق", fontSize = 16.sp) }
            // (Build 57: مسح التفريغ المحفوظ — تأكيد من خطوتين، بدل ما تحفظ
            // حاجة تانية فوقه عشان تمسحه.)
            if (viewModel.isTranscriptionSaved) {
                Spacer(Modifier.height(12.dp))
                if (!confirmDeleteTranscription) {
                    OutlinedButton(
                        onClick = { confirmDeleteTranscription = true },
                        modifier = Modifier.fillMaxWidth().height(52.dp)
                    ) { Text("🗑️ امسح المحفوظ", fontSize = 16.sp) }
                } else {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Text("امسح التفريغ المحفوظ؟", fontSize = 15.sp, modifier = Modifier.weight(1f))
                        OutlinedButton(
                            onClick = {
                                viewModel.deleteSavedTranscription()
                                confirmDeleteTranscription = false
                            },
                            modifier = Modifier.height(48.dp)
                        ) { Text("تأكيد", fontSize = 15.sp) }
                        OutlinedButton(
                            onClick = { confirmDeleteTranscription = false },
                            modifier = Modifier.height(48.dp)
                        ) { Text("إلغاء", fontSize = 15.sp) }
                    }
                }
            }
            Spacer(Modifier.height(12.dp))
            Button(
                onClick = {
                    viewModel.useTranscriptionAsSpeakText()
                    onGoToSpeak()
                },
                modifier = Modifier.fillMaxWidth().height(56.dp)
            ) { Text("ابعته للنطق 🔊", fontSize = 18.sp) }
        }
        Spacer(Modifier.height(24.dp))
    }
}
