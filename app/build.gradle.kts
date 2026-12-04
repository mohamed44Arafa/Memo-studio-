plugins {
    id("com.android.application")
    id("org.jetbrains.kotlin.android")
}

import java.io.File
import java.util.Base64

// فك تشفير ملف التوقيع: الملف المحفوظ في الريبو نسخة base64 نصية من الـ keystore
// (أدوات الرفع مبتقبلش ملفات ثنائية)، فإعدادات البناء تحوّلها لملف keystore
// ثنائي في مجلد build قبل التوقيع — وده اللي بيتوقع بيه التطبيق فعلاً.
// (ملحوظة: لازم الـ import فوق — كتابة java.io.File كاملة من غير import
//  مبتتقبلش في ملفات إعدادات جرادل، وده كان سبب فشل البناء.)
val keystoreB64File = File(rootDir, "keystore/memo-voice-studio.keystore")
val decodedKeystoreFile = File(buildDir, "keystore/memo-voice-studio.keystore")
if (keystoreB64File.exists()) {
    val decoded = Base64.getDecoder().decode(keystoreB64File.readText().trim())
    if (!decodedKeystoreFile.exists() || !decodedKeystoreFile.readBytes().contentEquals(decoded)) {
        decodedKeystoreFile.parentFile.mkdirs()
        decodedKeystoreFile.writeBytes(decoded)
    }
}

android {
    namespace = "com.memo.voicestudio"
    compileSdk = 34

    defaultConfig {
        applicationId = "com.memo.voicestudio"
        minSdk = 26
        targetSdk = 34
        // (Build 70: رجوع لكود Build 61 — versionCode مرفوع فوق كل النسخ
        // اللي فاتت عشان النسخة دي تتثبت فوق Build 68 من غير مسح، والمفاتيح تفضل.)
        // (Build 73: سرعة التوليد + إيقاف/استكمال أوضح + التفريغ الفاضي بيبدّل للمزود اللي بعده.)
        // (Build 74: رفض Groq 403 من الشبكة بيبدّل لـ Deepgram بدل ما يوقف السلسلة.)
        // (Build 75: تصنيف نوع أصوات Gemini مكتمل للـ 30 صوت — Callirrhoe و Gacrux ست، مش راجل.)
        versionCode = 73
        versionName = "1.0.73"
    }

    // توقيع ثابت لكل النسخ (Build 24 وما بعدها): ملف keystore واحد محفوظ في
    // الريبو، عشان أي نسخة جديدة تتثبت فوق القديمة من غير تعارض في التوقيع.
    // ملحوظة: كلمة السر موجودة هنا لأن الريبو شخصي — لو التطبيق اتنشر على
    // Play Store لازم مفتاح خاص منفصل.
    signingConfigs {
        // "debug" موجود أصلاً افتراضيًا — بنعدّل عليه مش بنعمل واحد جديد.
        // storeFile هو الملف الثنائي اللي اتفك تشفيره فوق (مش الملف النصي في الريبو).
        getByName("debug") {
            storeFile = decodedKeystoreFile
            storePassword = "memo1234"
            keyAlias = "memo"
            keyPassword = "memo1234"
        }
    }

    buildTypes {
        debug {
            signingConfig = signingConfigs.getByName("debug")
        }
        release {
            isMinifyEnabled = false
            proguardFiles(getDefaultProguardFile("proguard-android-optimize.txt"), "proguard-rules.pro")
        }
    }
    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }
    kotlinOptions {
        jvmTarget = "17"
    }
    buildFeatures {
        compose = true
    }
    composeOptions {
        kotlinCompilerExtensionVersion = "1.5.14"
    }
}

dependencies {
    val composeBom = platform("androidx.compose:compose-bom:2024.09.00")
    implementation(composeBom)
    androidTestImplementation(composeBom)

    implementation("androidx.core:core-ktx:1.13.1")
    implementation("androidx.activity:activity-compose:1.9.2")
    implementation("androidx.compose.ui:ui")
    implementation("androidx.compose.ui:ui-graphics")
    implementation("androidx.compose.ui:ui-tooling-preview")
    implementation("androidx.compose.material3:material3")
    implementation("androidx.lifecycle:lifecycle-viewmodel-compose:2.8.5")
    implementation("androidx.lifecycle:lifecycle-runtime-compose:2.8.5")

    // Coroutines (Dispatchers, launch, withContext) — used by the repository and ViewModel
    implementation("org.jetbrains.kotlinx:kotlinx-coroutines-android:1.7.3")

    // Gemini API (Retrofit + OkHttp)
    implementation("com.squareup.retrofit2:retrofit:2.11.0")
    implementation("com.squareup.retrofit2:converter-gson:2.11.0")
    implementation("com.squareup.okhttp3:okhttp:4.12.0")

    // Encrypted on-device storage for the API key
    implementation("androidx.security:security-crypto:1.0.0")

    // PDF text extraction (falls back to Gemini OCR when the PDF has no text layer)
    implementation("com.tom-roush:pdfbox-android:2.0.27.0")

    debugImplementation("androidx.compose.ui:ui-tooling")
    debugImplementation("androidx.compose.ui:ui-test-manifest")
}
