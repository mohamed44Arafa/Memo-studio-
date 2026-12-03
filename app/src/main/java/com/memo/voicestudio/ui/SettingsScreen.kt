package com.memo.voicestudio.ui

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.Button
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.FilterChip
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalUriHandler
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.memo.voicestudio.data.GeminiRepository
import com.memo.voicestudio.data.UsageStore
import com.memo.voicestudio.data.VoiceTutTts

@Composable
fun SettingsScreen(viewModel: MainViewModel) {
    var keyInput by rememberSaveable(viewModel.apiKey) { mutableStateOf(viewModel.apiKey) }
    var groqInput by rememberSaveable(viewModel.groqApiKey) { mutableStateOf(viewModel.groqApiKey) }
    var azureInput by rememberSaveable(viewModel.azureApiKey) { mutableStateOf(viewModel.azureApiKey) }
    var regionInput by rememberSaveable(viewModel.azureRegion) { mutableStateOf(viewModel.azureRegion) }
    var deepgramInput by rememberSaveable(viewModel.deepgramApiKey) { mutableStateOf(viewModel.deepgramApiKey) }
    var elevenLabsInput by rememberSaveable(viewModel.elevenLabsApiKey) { mutableStateOf(viewModel.elevenLabsApiKey) }
    var cartesiaInput by rememberSaveable(viewModel.cartesiaApiKey) { mutableStateOf(viewModel.cartesiaApiKey) }
    var ocrSpaceInput by rememberSaveable(viewModel.ocrSpaceApiKey) { mutableStateOf(viewModel.ocrSpaceApiKey) }
    // (Build 56: خانات المفتاح التاني + OpenRouter.)
    var keyInput2 by rememberSaveable(viewModel.apiKey2) { mutableStateOf(viewModel.apiKey2) }
    var groqInput2 by rememberSaveable(viewModel.groqApiKey2) { mutableStateOf(viewModel.groqApiKey2) }
    var deepgramInput2 by rememberSaveable(viewModel.deepgramApiKey2) { mutableStateOf(viewModel.deepgramApiKey2) }
    var elevenLabsInput2 by rememberSaveable(viewModel.elevenLabsApiKey2) { mutableStateOf(viewModel.elevenLabsApiKey2) }
    var cartesiaInput2 by rememberSaveable(viewModel.cartesiaApiKey2) { mutableStateOf(viewModel.cartesiaApiKey2) }
    var openRouterInput by rememberSaveable(viewModel.openRouterApiKey) { mutableStateOf(viewModel.openRouterApiKey) }
    // (Build 59: قايمة اختيار صوت VoiceTuT — بتتفتح من زرار جنب شريحة VoiceTuT.)
    var voiceTutSpeakerMenuExpanded by remember { mutableStateOf(false) }

    // (LazyColumn — Build 60: ده لازم يكون هنا في مستوى الشاشة مش جوه item،
    // عشان لو كان جوه item كان هيتنفذ من جديد كل مرة قسم "الاستهلاك" يرجع يبان
    // على الشاشة بعد السكرول.)
    LaunchedEffect(Unit) {
        viewModel.refreshUsage()
        // (Build 60: حالة حزمة "من غير نت" — متحمّلة ولا لأ.)
        viewModel.refreshOfflinePackStatus()
        // (Build 65: حالة النت — للّافتة «مفيش نت» والتبديل للحزمة.)
        viewModel.refreshConnectivity()
    }

    LazyColumn(
        modifier = Modifier
            .fillMaxSize()
            .padding(20.dp)
    ) {
        item {
        Text("الإعدادات", fontSize = 24.sp, fontWeight = FontWeight.Bold)
        Spacer(Modifier.height(16.dp))

        Text(
            "مفتاح Gemini API (مجاني)",
            fontSize = 18.sp,
            fontWeight = FontWeight.Bold
        )
        Spacer(Modifier.height(8.dp))
        Text(
            "التطبيق بيستخدم حساب Google المجاني بتاعك — المفتاح محفوظ على موبايلك بس ومش بيتبعت لأي مكان غير Google.",
            fontSize = 16.sp
        )
        Spacer(Modifier.height(12.dp))

        OutlinedTextField(
            value = keyInput,
            onValueChange = { keyInput = it },
            label = { Text("الصق المفتاح هنا") },
            singleLine = true,
            visualTransformation = PasswordVisualTransformation(),
            keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Password),
            modifier = Modifier.fillMaxWidth()
        )
        Spacer(Modifier.height(12.dp))

        Button(
            onClick = { viewModel.saveApiKey(keyInput) },
            modifier = Modifier.fillMaxWidth().height(56.dp)
        ) { Text("حفظ المفتاح", fontSize = 18.sp) }

        Spacer(Modifier.height(12.dp))

        OutlinedButton(
            onClick = { viewModel.testKey() },
            enabled = !viewModel.isTestingKey && viewModel.apiKey.isNotBlank(),
            modifier = Modifier.fillMaxWidth().height(52.dp)
        ) { Text("اختبر المفتاح", fontSize = 16.sp) }

        if (viewModel.isTestingKey) {
            Spacer(Modifier.height(12.dp))
            CircularProgressIndicator()
        }
        if (viewModel.keyTest != null) {
            Spacer(Modifier.height(12.dp))
            Text(viewModel.keyTest ?: "", fontSize = 16.sp, fontWeight = FontWeight.Bold)
        }

        // (Build 56: المفتاح التاني — من حساب Google تاني، اختياري؛
        // بيتجرّب لو المفتاح الأول خلّص ليمته.)
        SecondKeySlot(
            label = "المفتاح الثاني (اختياري)",
            hint = "الصق المفتاح الثاني هنا",
            value = keyInput2,
            onValueChange = { keyInput2 = it },
            saveText = "حفظ المفتاح الثاني",
            onSave = { viewModel.saveApiKey2(keyInput2) },
            testText = "اختبر المفتاح الثاني",
            onTest = { viewModel.testKey2() },
            testEnabled = viewModel.apiKey2.isNotBlank(),
            isTesting = viewModel.isTestingKey2,
            testResult = viewModel.key2Test
        )
        Spacer(Modifier.height(8.dp))
        Text("مفتاح من حساب Google تاني — بيتجرّب لو المفتاح الأول خلّص ليمته.", fontSize = 14.sp)

        }
        item {
        Spacer(Modifier.height(24.dp))
        Text("إزاي تجيب مفتاح مجاني؟", fontSize = 18.sp, fontWeight = FontWeight.Bold)
        Spacer(Modifier.height(8.dp))
        Text(
            "1) افتح Chrome وادخل على: aistudio.google.com/apikey\n" +
                "2) سجّل دخول بحساب Google بتاعك\n" +
                "3) اضغط على زر Create API key\n" +
                "4) انسخ المفتاح والصقه هنا واضغط حفظ\n" +
                "5) اضغط اختبر المفتاح عشان تتأكد إنه شغال",
            fontSize = 16.sp
        )

        }
        item {
        Spacer(Modifier.height(24.dp))
        Text("حدود الباقة المجانية", fontSize = 18.sp, fontWeight = FontWeight.Bold)
        Spacer(Modifier.height(8.dp))
        Text(
            "• التفريغ: ببلاش لحد ساعة صوت في المرة الواحدة، وحوالي 25 مرة في اليوم.\n" +
                "• الصوت: ببلاش بحد يومي صغير — لو خلص الحد، استنى لليوم اللي بعده.\n" +
                "• لو الاستخدام زاد عن الحد المجاني، الخدمة بتوقف مؤقتًا ومش بتخصم فلوس من غير إذنك.",
            fontSize = 16.sp
        )

        // (Build 54: الاستهلاك — عدّاد محلي لكل مزود جنب الليمت بتاعه،
        // وElevenLabs رصيده الحقيقي من السيرفر. العداد بيحسب اللي بيعدّي
        // من البرنامج بس — مش اللي بتستخدمه برّه البرنامج.)
        }
        item {
        Spacer(Modifier.height(24.dp))
        Text("الاستهلاك", fontSize = 18.sp, fontWeight = FontWeight.Bold)
        Spacer(Modifier.height(8.dp))
        Text(
            "العداد بيحسب اللي بيعدّي من البرنامج بس — مش اللي بتستخدمه برّه البرنامج.",
            fontSize = 16.sp
        )
        Spacer(Modifier.height(12.dp))
        key(viewModel.usageVersion) {
            val usage = viewModel.usageStore
            Text("صوت Gemini — النهاردة:", fontSize = 16.sp, fontWeight = FontWeight.Bold)
            for (model in GeminiRepository.GEMINI_TTS_MODELS) {
                Text(
                    "• ${UsageStore.ttsModelShortName(model)}: المفتاح 1: ${usage.geminiTtsCount(model, 1)} / 10 — المفتاح 2: ${usage.geminiTtsCount(model, 2)} / 10",
                    fontSize = 16.sp
                )
            }
            Spacer(Modifier.height(8.dp))
            Text("• تفريغ Gemini: ${usage.geminiTranscriptionCount()} / 25 طلب النهاردة", fontSize = 16.sp)
            Text("• تفريغ Groq: ${usage.groqMinutesToday()} دقيقة من 8 ساعات النهاردة", fontSize = 16.sp)
            Text("• تفريغ Deepgram: ${usage.deepgramRequestsToday()} طلبات — الرصيد 200 دولار", fontSize = 16.sp)
            // (Build 56: عدّاد كتابة حوار البودكاست بـ OpenRouter.)
            Text("• كتابة حوار OpenRouter: ${usage.openRouterScriptRequestsToday()} طلبات", fontSize = 16.sp)
            Text("• صوت Cartesia: ${usage.cartesiaCharsThisMonth()} / 20,000 حرف الشهر ده", fontSize = 16.sp)
            // (Build 58: عدّاد طلبات VoiceTuT.)
            Text("• صوت VoiceTuT: ${usage.voiceTutRequestsToday()} طلبات النهاردة", fontSize = 16.sp)
            val elevenBalance = viewModel.elevenLabsBalance
            Text(
                "• صوت ElevenLabs: " + when {
                    viewModel.isFetchingElevenLabsBalance -> "…"
                    elevenBalance != null -> "متبقي ${elevenBalance.remaining} نقطة من ${elevenBalance.limit}"
                    viewModel.elevenLabsBalanceError -> "تعذّر جلب الرصيد"
                    else -> "—"
                },
                fontSize = 16.sp
            )
            Text("• صوت Edge TTS: من غير ليمت", fontSize = 16.sp)
            Text("• صوت النظام: من غير ليمت", fontSize = 16.sp)
            Text(
                "• صوت Azure: " + if (viewModel.azureApiKey.isBlank()) "مش متظبط" else "—",
                fontSize = 16.sp
            )
        }
        Spacer(Modifier.height(12.dp))
        OutlinedButton(
            onClick = { viewModel.refreshUsage() },
            enabled = !viewModel.isFetchingElevenLabsBalance,
            modifier = Modifier.fillMaxWidth().height(52.dp)
        ) { Text("حدّث", fontSize = 16.sp) }
        Spacer(Modifier.height(12.dp))
        OutlinedButton(
            onClick = { viewModel.resetUsageCounters() },
            modifier = Modifier.fillMaxWidth().height(52.dp)
        ) { Text("تصفير العدادات", fontSize = 16.sp) }
        if (viewModel.usageResetMessage.isNotBlank()) {
            Spacer(Modifier.height(8.dp))
            Text(viewModel.usageResetMessage, fontSize = 16.sp, fontWeight = FontWeight.Bold)
        }

        }
        item {
        Spacer(Modifier.height(24.dp))
        Text("مفاتيح احتياطية (للتبديل التلقائي)", fontSize = 18.sp, fontWeight = FontWeight.Bold)
        Spacer(Modifier.height(8.dp))
        Text(
            "لو خلص ليمت Gemini، التطبيق ينقل لوحده على البديل من غير ما تعمل حاجة — بس لازم تحط مفاتيحهم هنا الأول. المفاتيح محفوظة مشفّرة على موبايلك بس.",
            fontSize = 16.sp
        )
        Spacer(Modifier.height(12.dp))
        Text("مفتاح Groq (للتفريغ)", fontSize = 16.sp, fontWeight = FontWeight.Bold)
        Spacer(Modifier.height(8.dp))
        OutlinedTextField(
            value = groqInput,
            onValueChange = { groqInput = it },
            label = { Text("الصق مفتاح Groq هنا") },
            singleLine = true,
            visualTransformation = PasswordVisualTransformation(),
            keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Password),
            modifier = Modifier.fillMaxWidth()
        )
        Spacer(Modifier.height(12.dp))
        Button(
            onClick = { viewModel.saveGroqApiKey(groqInput) },
            modifier = Modifier.fillMaxWidth().height(52.dp)
        ) { Text("حفظ مفتاح Groq", fontSize = 16.sp) }
        Spacer(Modifier.height(12.dp))
        OutlinedButton(
            onClick = { viewModel.testGroqKey() },
            enabled = !viewModel.isTestingGroqKey && viewModel.groqApiKey.isNotBlank(),
            modifier = Modifier.fillMaxWidth().height(52.dp)
        ) { Text("اختبر مفتاح Groq", fontSize = 16.sp) }
        if (viewModel.isTestingGroqKey) {
            Spacer(Modifier.height(12.dp))
            CircularProgressIndicator()
            Spacer(Modifier.height(8.dp))
            Text("جارٍ الاختبار…", fontSize = 16.sp)
        }
        if (viewModel.groqKeyTest != null) {
            Spacer(Modifier.height(12.dp))
            Text(viewModel.groqKeyTest ?: "", fontSize = 16.sp, fontWeight = FontWeight.Bold)
        }
        SecondKeySlot(
            label = "المفتاح الثاني (اختياري)",
            hint = "الصق مفتاح Groq الثاني هنا",
            value = groqInput2,
            onValueChange = { groqInput2 = it },
            saveText = "حفظ المفتاح الثاني",
            onSave = { viewModel.saveGroqApiKey2(groqInput2) },
            testText = "اختبر المفتاح الثاني",
            onTest = { viewModel.testGroqKey2() },
            testEnabled = viewModel.groqApiKey2.isNotBlank(),
            isTesting = viewModel.isTestingGroqKey2,
            testResult = viewModel.groqKey2Test
        )
        Spacer(Modifier.height(8.dp))
        Text("مجاني ومن غير كارت — من console.groq.com/keys", fontSize = 14.sp)
        }
        item {
        Spacer(Modifier.height(20.dp))
        Text("مفتاح Azure (للصوت)", fontSize = 16.sp, fontWeight = FontWeight.Bold)
        Spacer(Modifier.height(8.dp))
        OutlinedTextField(
            value = azureInput,
            onValueChange = { azureInput = it },
            label = { Text("الصق مفتاح Azure هنا") },
            singleLine = true,
            visualTransformation = PasswordVisualTransformation(),
            keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Password),
            modifier = Modifier.fillMaxWidth()
        )
        Spacer(Modifier.height(12.dp))
        OutlinedTextField(
            value = regionInput,
            onValueChange = { regionInput = it },
            label = { Text("منطقة Azure (مثال: westeurope)") },
            singleLine = true,
            modifier = Modifier.fillMaxWidth()
        )
        Spacer(Modifier.height(12.dp))
        Button(
            onClick = { viewModel.saveAzureApiKey(azureInput); viewModel.saveAzureRegion(regionInput) },
            modifier = Modifier.fillMaxWidth().height(52.dp)
        ) { Text("حفظ مفتاح Azure", fontSize = 16.sp) }
        Spacer(Modifier.height(12.dp))
        OutlinedButton(
            onClick = { viewModel.testAzureKey() },
            enabled = !viewModel.isTestingAzureKey && viewModel.azureApiKey.isNotBlank(),
            modifier = Modifier.fillMaxWidth().height(52.dp)
        ) { Text("اختبر مفتاح Azure", fontSize = 16.sp) }
        if (viewModel.isTestingAzureKey) {
            Spacer(Modifier.height(12.dp))
            CircularProgressIndicator()
            Spacer(Modifier.height(8.dp))
            Text("جارٍ الاختبار…", fontSize = 16.sp)
        }
        if (viewModel.azureKeyTest != null) {
            Spacer(Modifier.height(12.dp))
            Text(viewModel.azureKeyTest ?: "", fontSize = 16.sp, fontWeight = FontWeight.Bold)
        }
        Spacer(Modifier.height(8.dp))
        Text("فيه صوت مصري — من Azure، وممكن يطلب كارت.", fontSize = 14.sp)
        }
        item {
        Spacer(Modifier.height(20.dp))
        Text("مفتاح Deepgram (للتفريغ)", fontSize = 16.sp, fontWeight = FontWeight.Bold)
        Spacer(Modifier.height(8.dp))
        OutlinedTextField(
            value = deepgramInput,
            onValueChange = { deepgramInput = it },
            label = { Text("الصق مفتاح Deepgram هنا") },
            singleLine = true,
            visualTransformation = PasswordVisualTransformation(),
            keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Password),
            modifier = Modifier.fillMaxWidth()
        )
        Spacer(Modifier.height(12.dp))
        Button(
            onClick = { viewModel.saveDeepgramApiKey(deepgramInput) },
            modifier = Modifier.fillMaxWidth().height(52.dp)
        ) { Text("حفظ مفتاح Deepgram", fontSize = 16.sp) }
        Spacer(Modifier.height(12.dp))
        OutlinedButton(
            onClick = { viewModel.testDeepgramKey() },
            enabled = !viewModel.isTestingDeepgramKey && viewModel.deepgramApiKey.isNotBlank(),
            modifier = Modifier.fillMaxWidth().height(52.dp)
        ) { Text("اختبر مفتاح Deepgram", fontSize = 16.sp) }
        if (viewModel.isTestingDeepgramKey) {
            Spacer(Modifier.height(12.dp))
            CircularProgressIndicator()
            Spacer(Modifier.height(8.dp))
            Text("جارٍ الاختبار…", fontSize = 16.sp)
        }
        if (viewModel.deepgramKeyTest != null) {
            Spacer(Modifier.height(12.dp))
            Text(viewModel.deepgramKeyTest ?: "", fontSize = 16.sp, fontWeight = FontWeight.Bold)
        }
        SecondKeySlot(
            label = "المفتاح الثاني (اختياري)",
            hint = "الصق مفتاح Deepgram الثاني هنا",
            value = deepgramInput2,
            onValueChange = { deepgramInput2 = it },
            saveText = "حفظ المفتاح الثاني",
            onSave = { viewModel.saveDeepgramApiKey2(deepgramInput2) },
            testText = "اختبر المفتاح الثاني",
            onTest = { viewModel.testDeepgramKey2() },
            testEnabled = viewModel.deepgramApiKey2.isNotBlank(),
            isTesting = viewModel.isTestingDeepgramKey2,
            testResult = viewModel.deepgramKey2Test
        )
        Spacer(Modifier.height(8.dp))
        Text("من deepgram.com ← Console ← API Keys — رصيد ٢٠٠ دولار مرة واحدة", fontSize = 14.sp)
        }
        item {
        Spacer(Modifier.height(20.dp))
        Text("مفتاح ElevenLabs (للصوت)", fontSize = 16.sp, fontWeight = FontWeight.Bold)
        Spacer(Modifier.height(8.dp))
        OutlinedTextField(
            value = elevenLabsInput,
            onValueChange = { elevenLabsInput = it },
            label = { Text("الصق مفتاح ElevenLabs هنا") },
            singleLine = true,
            visualTransformation = PasswordVisualTransformation(),
            keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Password),
            modifier = Modifier.fillMaxWidth()
        )
        Spacer(Modifier.height(12.dp))
        Button(
            onClick = { viewModel.saveElevenLabsApiKey(elevenLabsInput) },
            modifier = Modifier.fillMaxWidth().height(52.dp)
        ) { Text("حفظ مفتاح ElevenLabs", fontSize = 16.sp) }
        Spacer(Modifier.height(12.dp))
        OutlinedButton(
            onClick = { viewModel.testElevenLabsKey() },
            enabled = !viewModel.isTestingElevenLabsKey && viewModel.elevenLabsApiKey.isNotBlank(),
            modifier = Modifier.fillMaxWidth().height(52.dp)
        ) { Text("اختبر مفتاح ElevenLabs", fontSize = 16.sp) }
        if (viewModel.isTestingElevenLabsKey) {
            Spacer(Modifier.height(12.dp))
            CircularProgressIndicator()
            Spacer(Modifier.height(8.dp))
            Text("جارٍ الاختبار…", fontSize = 16.sp)
        }
        if (viewModel.elevenLabsKeyTest != null) {
            Spacer(Modifier.height(12.dp))
            Text(viewModel.elevenLabsKeyTest ?: "", fontSize = 16.sp, fontWeight = FontWeight.Bold)
        }
        SecondKeySlot(
            label = "المفتاح الثاني (اختياري)",
            hint = "الصق مفتاح ElevenLabs الثاني هنا",
            value = elevenLabsInput2,
            onValueChange = { elevenLabsInput2 = it },
            saveText = "حفظ المفتاح الثاني",
            onSave = { viewModel.saveElevenLabsApiKey2(elevenLabsInput2) },
            testText = "اختبر المفتاح الثاني",
            onTest = { viewModel.testElevenLabsKey2() },
            testEnabled = viewModel.elevenLabsApiKey2.isNotBlank(),
            isTesting = viewModel.isTestingElevenLabsKey2,
            testResult = viewModel.elevenLabsKey2Test
        )
        Spacer(Modifier.height(8.dp))
        Text("من elevenlabs.io — مفتاح API — ١٠ آلاف نقطة كل شهر", fontSize = 14.sp)
        }
        item {
        Spacer(Modifier.height(20.dp))
        Text("مفتاح Cartesia (للصوت)", fontSize = 16.sp, fontWeight = FontWeight.Bold)
        Spacer(Modifier.height(8.dp))
        OutlinedTextField(
            value = cartesiaInput,
            onValueChange = { cartesiaInput = it },
            label = { Text("الصق مفتاح Cartesia هنا") },
            singleLine = true,
            visualTransformation = PasswordVisualTransformation(),
            keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Password),
            modifier = Modifier.fillMaxWidth()
        )
        Spacer(Modifier.height(12.dp))
        Button(
            onClick = { viewModel.saveCartesiaApiKey(cartesiaInput) },
            modifier = Modifier.fillMaxWidth().height(52.dp)
        ) { Text("حفظ مفتاح Cartesia", fontSize = 16.sp) }
        Spacer(Modifier.height(12.dp))
        OutlinedButton(
            onClick = { viewModel.testCartesiaKey() },
            enabled = !viewModel.isTestingCartesiaKey && viewModel.cartesiaApiKey.isNotBlank(),
            modifier = Modifier.fillMaxWidth().height(52.dp)
        ) { Text("اختبر مفتاح Cartesia", fontSize = 16.sp) }
        if (viewModel.isTestingCartesiaKey) {
            Spacer(Modifier.height(12.dp))
            CircularProgressIndicator()
            Spacer(Modifier.height(8.dp))
            Text("جارٍ الاختبار…", fontSize = 16.sp)
        }
        if (viewModel.cartesiaKeyTest != null) {
            Spacer(Modifier.height(12.dp))
            Text(viewModel.cartesiaKeyTest ?: "", fontSize = 16.sp, fontWeight = FontWeight.Bold)
        }
        SecondKeySlot(
            label = "المفتاح الثاني (اختياري)",
            hint = "الصق مفتاح Cartesia الثاني هنا",
            value = cartesiaInput2,
            onValueChange = { cartesiaInput2 = it },
            saveText = "حفظ المفتاح الثاني",
            onSave = { viewModel.saveCartesiaApiKey2(cartesiaInput2) },
            testText = "اختبر المفتاح الثاني",
            onTest = { viewModel.testCartesiaKey2() },
            testEnabled = viewModel.cartesiaApiKey2.isNotBlank(),
            isTesting = viewModel.isTestingCartesiaKey2,
            testResult = viewModel.cartesiaKey2Test
        )
        Spacer(Modifier.height(8.dp))
        Text("من cartesia.ai ← Play ← API key — ٢٠ ألف نقطة كل شهر", fontSize = 14.sp)
        }
        item {
        Spacer(Modifier.height(20.dp))
        // (Build 56: مفتاح OpenRouter — بديل تالت لكتابة حوار البودكاست لما Gemini وGroq يفشلوا.)
        Text("مفتاح OpenRouter (لحوار البودكاست)", fontSize = 16.sp, fontWeight = FontWeight.Bold)
        Spacer(Modifier.height(8.dp))
        Text("بديل تالت لكتابة حوار البودكاست لما Gemini وGroq يفشلوا — موديلات مجانية (50 طلب في اليوم).", fontSize = 16.sp)
        SecondKeySlot(
            label = "مفتاح OpenRouter",
            hint = "الصق مفتاح OpenRouter هنا",
            value = openRouterInput,
            onValueChange = { openRouterInput = it },
            saveText = "حفظ مفتاح OpenRouter",
            onSave = { viewModel.saveOpenRouterApiKey(openRouterInput) },
            testText = "اختبر مفتاح OpenRouter",
            onTest = { viewModel.testOpenRouterKey() },
            testEnabled = viewModel.openRouterApiKey.isNotBlank(),
            isTesting = viewModel.isTestingOpenRouterKey,
            testResult = viewModel.openRouterKeyTest
        )
        Spacer(Modifier.height(8.dp))
        Text("من openrouter.ai ← حساب مجاني — الموديلات المجانية 50 طلب في اليوم", fontSize = 14.sp)
        }
        item {
        Spacer(Modifier.height(20.dp))
        Text("مفتاح OCR.space (قارئ احتياطي لصور الـ PDF)", fontSize = 16.sp, fontWeight = FontWeight.Bold)
        Spacer(Modifier.height(8.dp))
        OutlinedTextField(
            value = ocrSpaceInput,
            onValueChange = { ocrSpaceInput = it },
            label = { Text("الصق مفتاح OCR.space هنا") },
            singleLine = true,
            visualTransformation = PasswordVisualTransformation(),
            keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Password),
            modifier = Modifier.fillMaxWidth()
        )
        Spacer(Modifier.height(12.dp))
        Button(
            onClick = { viewModel.saveOcrSpaceApiKey(ocrSpaceInput) },
            modifier = Modifier.fillMaxWidth().height(52.dp)
        ) { Text("حفظ مفتاح OCR.space", fontSize = 16.sp) }
        Spacer(Modifier.height(12.dp))
        OutlinedButton(
            onClick = { viewModel.testOcrSpaceKey() },
            enabled = !viewModel.isTestingOcrSpaceKey && viewModel.ocrSpaceApiKey.isNotBlank(),
            modifier = Modifier.fillMaxWidth().height(52.dp)
        ) { Text("اختبر مفتاح OCR.space", fontSize = 16.sp) }
        if (viewModel.isTestingOcrSpaceKey) {
            Spacer(Modifier.height(12.dp))
            CircularProgressIndicator()
            Spacer(Modifier.height(8.dp))
            Text("جارٍ الاختبار…", fontSize = 16.sp)
        }
        if (viewModel.ocrSpaceKeyTest != null) {
            Spacer(Modifier.height(12.dp))
            Text(viewModel.ocrSpaceKeyTest ?: "", fontSize = 16.sp, fontWeight = FontWeight.Bold)
        }
        Spacer(Modifier.height(8.dp))
        Text("من ocr.space ← مفتاح مجاني — ٢٥ ألف قراءة كل شهر، من غير بطاقة", fontSize = 14.sp)

        }
        item {
        Spacer(Modifier.height(24.dp))
        Text("حزمة من غير نت", fontSize = 18.sp, fontWeight = FontWeight.Bold)
        Spacer(Modifier.height(8.dp))
        Text(
            "تفريغ وصوت بيشتغلوا على موبايلك من غير إنترنت ومن غير ليمت يومي — بعد ما الموديلات تتحمّل مرة واحدة (حوالي 240 ميجا، الأفضل على الواي فاي). التفريغ بموديل FastConformer مدرّب على العربي، والصوت فصحى بصوت ميرو — مش مصري.",
            fontSize = 16.sp
        )
        Spacer(Modifier.height(12.dp))
        Row(verticalAlignment = Alignment.CenterVertically) {
            Switch(
                checked = viewModel.offlinePackEnabled,
                onCheckedChange = { viewModel.saveOfflinePackEnabled(it) }
            )
            Text(
                if (viewModel.offlinePackEnabled) "الحزمة شغّالة" else "الحزمة مطفية",
                fontSize = 16.sp,
                modifier = Modifier.padding(start = 12.dp)
            )
        }
        if (viewModel.offlinePackEnabled) {
            Spacer(Modifier.height(12.dp))
            if (viewModel.offlinePackDownloaded) {
                Text("الحزمة متحمّلة وجاهزة ✔", fontSize = 16.sp, fontWeight = FontWeight.Bold)
                Spacer(Modifier.height(4.dp))
                Text("لو النت قطع، التفريغ والصوت هيشتغلوا من الحزمة لوحدهم من غير ما تعمل حاجة. والصوت تقدر تختاره من «مزود الصوت» تحت.", fontSize = 14.sp)
                Spacer(Modifier.height(12.dp))
                OutlinedButton(
                    onClick = { viewModel.testOfflineVoice() },
                    enabled = !viewModel.isTestingOfflineVoice,
                    modifier = Modifier.fillMaxWidth().height(52.dp)
                ) { Text("🔊 جرّب الصوت من غير نت", fontSize = 16.sp) }
                if (viewModel.isTestingOfflineVoice) {
                    Spacer(Modifier.height(8.dp))
                    Text("بنجرّب الصوت…", fontSize = 16.sp)
                }
                if (viewModel.offlineVoiceTestResult != null) {
                    Spacer(Modifier.height(8.dp))
                    Text(viewModel.offlineVoiceTestResult ?: "", fontSize = 16.sp, fontWeight = FontWeight.Bold)
                }
                // (Build 65: الحزمة القديمة موجودة والجديدة لسه — زر تحديث يدوي
                // لو التحميل التلقائي ما اشتغلش أو وقف.)
                if (viewModel.offlineNeedsUpgrade && !viewModel.offlineDownloading) {
                    Spacer(Modifier.height(12.dp))
                    Text("في نسخة جديدة من الحزمة: تفريغ أدق للمصري وصوت ميرو بدل كريم — حوالي 240 ميجا تحميل مرة واحدة.", fontSize = 14.sp)
                    Spacer(Modifier.height(8.dp))
                    OutlinedButton(
                        onClick = { viewModel.downloadOfflinePack() },
                        modifier = Modifier.fillMaxWidth().height(52.dp)
                    ) { Text("⬆ حدّث الحزمة", fontSize = 16.sp) }
                }
            } else {
                if (viewModel.offlineDownloading) {
                    LinearProgressIndicator(
                        progress = viewModel.offlineDownloadProgress,
                        modifier = Modifier.fillMaxWidth()
                    )
                    Spacer(Modifier.height(8.dp))
                }
                Text(viewModel.offlineDownloadStatus ?: "بنحمّل الحزمة…", fontSize = 16.sp)
                if (!viewModel.offlineDownloading) {
                    Spacer(Modifier.height(12.dp))
                    OutlinedButton(
                        onClick = { viewModel.downloadOfflinePack() },
                        modifier = Modifier.fillMaxWidth().height(52.dp)
                    ) { Text("حمّل الحزمة", fontSize = 16.sp) }
                }
            }
            // (Build 65: اقتراح مرة واحدة بعد أول تحميل ناجح — اختيار صوت من غير نت،
            // من غير ما نغيّر اختيار المستخدم لوحده.)
            if (viewModel.showOfflineVoicePrompt) {
                Spacer(Modifier.height(12.dp))
                Text("الحزمة اتحمّلت ✔ — عايز الصوت يبقى «من غير نت» على طول؟", fontSize = 16.sp, fontWeight = FontWeight.Bold)
                Spacer(Modifier.height(8.dp))
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    Button(
                        onClick = { viewModel.chooseOfflineVoice() },
                        modifier = Modifier.weight(1f).height(52.dp)
                    ) { Text("اختار صوت من غير نت", fontSize = 15.sp) }
                    OutlinedButton(
                        onClick = { viewModel.dismissOfflineVoicePrompt() },
                        modifier = Modifier.weight(1f).height(52.dp)
                    ) { Text("لأ، خلّيه زي ما هو", fontSize = 15.sp) }
                }
            }
        }

        }
        item {
        Spacer(Modifier.height(24.dp))
        Text("اختيار المزوّد يدويًا", fontSize = 18.sp, fontWeight = FontWeight.Bold)
        Spacer(Modifier.height(8.dp))
        Text(
            "لو اخترت مزوّد معيّن، التطبيق يبدأ بيه الأول، ولو وقع أو خلص يبدّل لوحده على باقي المزودين. المزودات اللي ملهاش مفتاح محفوظ مش بتظهر هنا.",
            fontSize = 16.sp
        )
        Spacer(Modifier.height(12.dp))
        Text("مزود التفريغ", fontSize = 16.sp, fontWeight = FontWeight.Bold)
        Spacer(Modifier.height(8.dp))
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            FilterChip(
                selected = viewModel.effectiveTranscriptionProvider() == "auto",
                onClick = { viewModel.saveTranscriptionProvider("auto") },
                label = { Text("تلقائي", fontSize = 16.sp) }
            )
            if (viewModel.apiKey.isNotBlank()) {
                FilterChip(
                    selected = viewModel.effectiveTranscriptionProvider() == "gemini",
                    onClick = { viewModel.saveTranscriptionProvider("gemini") },
                    label = { Text("Gemini", fontSize = 16.sp) }
                )
            }
            if (viewModel.groqApiKey.isNotBlank()) {
                FilterChip(
                    selected = viewModel.effectiveTranscriptionProvider() == "groq",
                    onClick = { viewModel.saveTranscriptionProvider("groq") },
                    label = { Text("Groq", fontSize = 16.sp) }
                )
            }
        }
        Spacer(Modifier.height(8.dp))
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            if (viewModel.deepgramApiKey.isNotBlank()) {
                FilterChip(
                    selected = viewModel.effectiveTranscriptionProvider() == "deepgram",
                    onClick = { viewModel.saveTranscriptionProvider("deepgram") },
                    label = { Text("Deepgram", fontSize = 16.sp) }
                )
            }
        }
        Spacer(Modifier.height(4.dp))
        Text("تلقائي = يجرب Gemini الأول ويبدل لوحده لو خلص أو وقع.", fontSize = 14.sp)
        Spacer(Modifier.height(16.dp))
        Text("مزود الصوت", fontSize = 16.sp, fontWeight = FontWeight.Bold)
        Spacer(Modifier.height(8.dp))
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            FilterChip(
                selected = viewModel.effectiveVoiceProvider() == "auto",
                onClick = { viewModel.saveVoiceProvider("auto") },
                label = { Text("تلقائي", fontSize = 16.sp) }
            )
            if (viewModel.apiKey.isNotBlank()) {
                FilterChip(
                    selected = viewModel.effectiveVoiceProvider() == "gemini",
                    onClick = { viewModel.saveVoiceProvider("gemini") },
                    label = { Text("Gemini", fontSize = 16.sp) }
                )
            }
            if (viewModel.azureApiKey.isNotBlank()) {
                FilterChip(
                    selected = viewModel.effectiveVoiceProvider() == "azure",
                    onClick = { viewModel.saveVoiceProvider("azure") },
                    label = { Text("Azure", fontSize = 16.sp) }
                )
            }
        }
        Spacer(Modifier.height(8.dp))
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            if (viewModel.elevenLabsApiKey.isNotBlank()) {
                FilterChip(
                    selected = viewModel.effectiveVoiceProvider() == "elevenlabs",
                    onClick = { viewModel.saveVoiceProvider("elevenlabs") },
                    label = { Text("ElevenLabs", fontSize = 16.sp) }
                )
            }
            if (viewModel.cartesiaApiKey.isNotBlank()) {
                FilterChip(
                    selected = viewModel.effectiveVoiceProvider() == "cartesia",
                    onClick = { viewModel.saveVoiceProvider("cartesia") },
                    label = { Text("Cartesia", fontSize = 16.sp) }
                )
            }
            // (Build 53: Edge TTS — صوت سلمى/شاكر من غير مفتاح، تجريبي وبيشتغل
            // من غير حساب. ممكن يفصل في أي وقت — لو حصل، السلسلة بتبدّل لوحدها.)
            FilterChip(
                selected = viewModel.effectiveVoiceProvider() == "edge",
                onClick = { viewModel.saveVoiceProvider("edge") },
                label = { Text("Edge TTS", fontSize = 16.sp) }
            )
            // (Build 52: صوت النظام — بديل أخير مجاني وبلا حدود، من غير مفتاح.)
            FilterChip(
                selected = viewModel.effectiveVoiceProvider() == "system",
                onClick = { viewModel.saveVoiceProvider("system") },
                label = { Text("صوت النظام", fontSize = 16.sp) }
            )
        }
        Spacer(Modifier.height(8.dp))
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            // (Build 58: VoiceTuT — صوت مصري من صفحة تجربة HuggingFace، من غير مفتاح.
            // يدوي بس — مش في السلسلة التلقائية. الصفحة ممكن تنام أو تفشل،
            // ولو حصل السلسلة بتبدّل لوحدها للمزود اللي بعده.)
            FilterChip(
                selected = viewModel.effectiveVoiceProvider() == "voicetut",
                onClick = { viewModel.saveVoiceProvider("voicetut") },
                label = { Text("VoiceTuT", fontSize = 16.sp) }
            )
            // (Build 60: الصوت من غير نت — بيظهر بس لما الحزمة مفعّلة ومتحمّلة.
            // فصحى بلكنة أردنية، مش مصري.)
            if (viewModel.isOfflinePackReady()) {
                FilterChip(
                    selected = viewModel.effectiveVoiceProvider() == "offline",
                    onClick = { viewModel.saveVoiceProvider("offline") },
                    label = { Text("من غير نت (فصحى)", fontSize = 16.sp) }
                )
            }
        }
        // (Build 59: اختيار صوت VoiceTuT من الـ 19 صوت — بيظهر لما VoiceTuT يكون المزوّد
        // المختار. اختيار الصوت بيظبط النوع تلقائي (راجل/ست)، زي صوت Gemini.)
        if (viewModel.effectiveVoiceProvider() == "voicetut") {
            Spacer(Modifier.height(8.dp))
            Text("صوت VoiceTuT", fontSize = 16.sp, fontWeight = FontWeight.Bold)
            Spacer(Modifier.height(8.dp))
            OutlinedButton(
                onClick = { voiceTutSpeakerMenuExpanded = true },
                modifier = Modifier.fillMaxWidth().height(52.dp)
            ) { Text("الصوت: ${viewModel.voiceTutSpeakerLabel()}", fontSize = 16.sp) }
            DropdownMenu(
                expanded = voiceTutSpeakerMenuExpanded,
                onDismissRequest = { voiceTutSpeakerMenuExpanded = false }
            ) {
                Text(
                    "رجالة 👨",
                    fontSize = 15.sp,
                    fontWeight = FontWeight.Bold,
                    modifier = Modifier.padding(horizontal = 12.dp, vertical = 8.dp)
                )
                for (sp in VoiceTutTts.MALE_SPEAKERS) {
                    DropdownMenuItem(
                        text = { Text("${sp.arabicName} (${sp.name})", fontSize = 16.sp) },
                        onClick = {
                            viewModel.saveVoiceTutSpeaker(sp.name)
                            voiceTutSpeakerMenuExpanded = false
                        }
                    )
                }
                Text(
                    "ستات 👩",
                    fontSize = 15.sp,
                    fontWeight = FontWeight.Bold,
                    modifier = Modifier.padding(horizontal = 12.dp, vertical = 8.dp)
                )
                for (sp in VoiceTutTts.FEMALE_SPEAKERS) {
                    DropdownMenuItem(
                        text = { Text("${sp.arabicName} (${sp.name})", fontSize = 16.sp) },
                        onClick = {
                            viewModel.saveVoiceTutSpeaker(sp.name)
                            voiceTutSpeakerMenuExpanded = false
                        }
                    )
                }
            }
            Spacer(Modifier.height(4.dp))
            Text("في البودكاست: المقدّم هو الصوت المختار، والضيف صوت من النوع المعاكس.", fontSize = 14.sp)
        }
        Spacer(Modifier.height(4.dp))
        Text("تلقائي = يجرب Gemini الأول ويبدل لوحده لو خلص أو وقع، وآخر بديل صوت النظام (مجاني وبلا حدود).", fontSize = 14.sp)
        Spacer(Modifier.height(16.dp))
        // (Build 53: حجم مقطع الصوت — مقطع أصغر بيقلل فرصة ما الليمت يخلص في النص.)
        Text("حجم المقطع", fontSize = 16.sp, fontWeight = FontWeight.Bold)
        Spacer(Modifier.height(8.dp))
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            for (size in listOf(1500, 2500, 3500, 5000)) {
                FilterChip(
                    selected = viewModel.ttsChunkChars == size,
                    onClick = { viewModel.saveTtsChunkChars(size) },
                    label = { Text("$size", fontSize = 16.sp) }
                )
            }
        }
        Spacer(Modifier.height(4.dp))
        Text("عدد الحروف في كل مقطع صوت — الافتراضي 2500.", fontSize = 14.sp)
        Spacer(Modifier.height(16.dp))
        Text("قارئ الصور", fontSize = 16.sp, fontWeight = FontWeight.Bold)
        Spacer(Modifier.height(8.dp))
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            FilterChip(
                selected = viewModel.effectiveOcrReader() == "auto",
                onClick = { viewModel.saveOcrReader("auto") },
                label = { Text("تلقائي", fontSize = 16.sp) }
            )
            if (viewModel.apiKey.isNotBlank()) {
                FilterChip(
                    selected = viewModel.effectiveOcrReader() == "gemini",
                    onClick = { viewModel.saveOcrReader("gemini") },
                    label = { Text("Gemini", fontSize = 16.sp) }
                )
            }
            if (viewModel.ocrSpaceApiKey.isNotBlank()) {
                FilterChip(
                    selected = viewModel.effectiveOcrReader() == "ocrspace",
                    onClick = { viewModel.saveOcrReader("ocrspace") },
                    label = { Text("OCR.space", fontSize = 16.sp) }
                )
            }
        }
        Spacer(Modifier.height(4.dp))
        Text("تلقائي = يجرب Gemini الأول، ولو فشل يجرب OCR.space. اختار OCR.space لو عايز تبدأ بيه على طول.", fontSize = 14.sp)

        // (Build 53: فحص التحديث — بيقارن تاريخ أحدث إصدار على GitHub مع تاريخ النسخة دي.)
        }
        item {
        Spacer(Modifier.height(24.dp))
        Text("التحديثات", fontSize = 18.sp, fontWeight = FontWeight.Bold)
        Spacer(Modifier.height(8.dp))
        val uriHandler = LocalUriHandler.current
        OutlinedButton(
            onClick = { viewModel.checkForUpdate() },
            enabled = !viewModel.isCheckingUpdate,
            modifier = Modifier.fillMaxWidth().height(52.dp)
        ) { Text("ابحث عن تحديث", fontSize = 16.sp) }
        if (viewModel.isCheckingUpdate) {
            Spacer(Modifier.height(12.dp))
            CircularProgressIndicator()
        }
        if (viewModel.updateCheckMessage.isNotBlank()) {
            Spacer(Modifier.height(12.dp))
            Text(viewModel.updateCheckMessage, fontSize = 16.sp, fontWeight = FontWeight.Bold)
        }
        if (viewModel.updateDownloadUrl.isNotBlank()) {
            Spacer(Modifier.height(12.dp))
            Button(
                onClick = { uriHandler.openUri(viewModel.updateDownloadUrl) },
                modifier = Modifier.fillMaxWidth().height(52.dp)
            ) { Text("نزّل التحديث", fontSize = 16.sp) }
        }

        }
        item {
        Spacer(Modifier.height(24.dp))
        Text("الخصوصية", fontSize = 18.sp, fontWeight = FontWeight.Bold)
        Spacer(Modifier.height(8.dp))
        Text(
            "• مفتاحك محفوظ مشفّر على جهازك بس.\n" +
                "• ملفاتك بتتبعت لـ Google للتفريغ وتوليد الصوت بس، ومش بتتشارك مع أي حد تاني.\n" +
                "• التطبيق مفيهوش حساب ولا تسجيل دخول.",
            fontSize = 16.sp
        )
        Spacer(Modifier.height(24.dp))
        }
    }
}

/** (Build 56) خانة مفتاح إضافي — حقل + حفظ + اختبار + نتيجة.
 *  بتتستخدم للمفتاح التاني تحت كل مزود من الخمسة، ولمفتاح OpenRouter. */
@Composable
private fun SecondKeySlot(
    label: String,
    hint: String,
    value: String,
    onValueChange: (String) -> Unit,
    saveText: String,
    onSave: () -> Unit,
    testText: String,
    onTest: () -> Unit,
    testEnabled: Boolean,
    isTesting: Boolean,
    testResult: String?
) {
    Spacer(Modifier.height(16.dp))
    Text(label, fontSize = 16.sp, fontWeight = FontWeight.Bold)
    Spacer(Modifier.height(8.dp))
    OutlinedTextField(
        value = value,
        onValueChange = onValueChange,
        label = { Text(hint) },
        singleLine = true,
        visualTransformation = PasswordVisualTransformation(),
        keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Password),
        modifier = Modifier.fillMaxWidth()
    )
    Spacer(Modifier.height(12.dp))
    Button(
        onClick = onSave,
        modifier = Modifier.fillMaxWidth().height(52.dp)
    ) { Text(saveText, fontSize = 16.sp) }
    Spacer(Modifier.height(12.dp))
    OutlinedButton(
        onClick = onTest,
        enabled = testEnabled && !isTesting,
        modifier = Modifier.fillMaxWidth().height(52.dp)
    ) { Text(testText, fontSize = 16.sp) }
    if (isTesting) {
        Spacer(Modifier.height(12.dp))
        CircularProgressIndicator()
        Spacer(Modifier.height(8.dp))
        Text("جارٍ الاختبار…", fontSize = 16.sp)
    }
    if (testResult != null) {
        Spacer(Modifier.height(12.dp))
        Text(testResult, fontSize = 16.sp, fontWeight = FontWeight.Bold)
    }
}
