plugins {
    id("com.android.application")
    id("org.jetbrains.kotlin.android")
    id("org.jetbrains.kotlin.plugin.compose")
    id("org.jetbrains.kotlin.plugin.serialization")
    id("com.google.devtools.ksp")
}

/// versionCode を git のコミット総数から計算する。
///
/// Play Console は同じ versionCode の AAB を再アップロードできないので、
/// 手で bump し忘れて何度もエラーになるのを避けるための自動採番。
/// - 各コミットで +1（HEAD のコミット数）
/// - shallow clone（depth=1）など履歴が無い環境では fallback (2) に落ちる
/// - GIME_VERSION_CODE 環境変数で明示的に上書き可能
private fun computeVersionCode(): Int {
    System.getenv("GIME_VERSION_CODE")?.toIntOrNull()?.let { return it }
    return try {
        val proc = ProcessBuilder("git", "rev-list", "--count", "HEAD")
            .directory(rootDir.parentFile)  // android/ → repo root
            .redirectErrorStream(true)
            .start()
        val out = proc.inputStream.bufferedReader().readText().trim()
        proc.waitFor()
        val n = out.toIntOrNull()
        if (n != null && n > 0) n else 2
    } catch (_: Exception) {
        2
    }
}

/// versionName（ストアとアプリの設定画面に出る番号）。
///
/// リリースのワークフローが GIME_VERSION_NAME で渡す（タグ・Release の番号と必ず揃う）。
/// 手元のビルドでは下の既定値 = **次に出す版**を使うので、リリースしたら上げておく。
private fun computeVersionName(): String =
    System.getenv("GIME_VERSION_NAME")?.takeIf { it.isNotBlank() } ?: "0.4.0"

android {
    namespace = "com.gime.android"
    compileSdk = 36

    defaultConfig {
        applicationId = "com.msonrm.gime"
        minSdk = 28
        // Google Play は 2026-08-31 から更新にも 36（Android 16）を求める
        targetSdk = 36
        versionCode = computeVersionCode()
        versionName = computeVersionName()

        // 変換エンジン（libhechima.so・libgime_pinyin.so）は 64 ビットの 2 つしか焼いていない。
        // ★絞らないと、AndroidX が持ち込む 32 ビットの .so のせいで 32 ビット端末にも配られ、
        //   日本語が変換できない版が入ってしまう
        ndk {
            abiFilters += listOf("arm64-v8a", "x86_64")
        }
    }

    signingConfigs {
        create("release") {
            // CI では ANDROID_KEYSTORE_FILE に復号後のパスを渡す。
            // ローカル開発者は ~/.gradle/gradle.properties に RELEASE_* を置いても良い。
            val storeFilePath = System.getenv("ANDROID_KEYSTORE_FILE")
                ?: (project.findProperty("RELEASE_STORE_FILE") as String?)
            val storePasswordValue = System.getenv("ANDROID_KEYSTORE_PASSWORD")
                ?: (project.findProperty("RELEASE_STORE_PASSWORD") as String?)
            val keyAliasValue = System.getenv("ANDROID_KEY_ALIAS")
                ?: (project.findProperty("RELEASE_KEY_ALIAS") as String?)
            val keyPasswordValue = System.getenv("ANDROID_KEY_PASSWORD")
                ?: (project.findProperty("RELEASE_KEY_PASSWORD") as String?)

            if (!storeFilePath.isNullOrBlank() && file(storeFilePath).exists()) {
                storeFile = file(storeFilePath)
                storePassword = storePasswordValue
                keyAlias = keyAliasValue
                keyPassword = keyPasswordValue
            }
        }
    }

    buildTypes {
        debug {
            // ★リリース版（署名が別）と**共存**させる。
            // 同じ applicationId だと INSTALL_FAILED_UPDATE_INCOMPATIBLE になり、
            // 実機に入れるのに既存アプリの削除（= 設定と学習の消失）が要る。
            // 別 ID にしておけば、リリース版を残したまま検証できて A/B も取れる。
            applicationIdSuffix = ".debug"
            versionNameSuffix = "-debug"
        }
        release {
            isMinifyEnabled = true
            proguardFiles(
                getDefaultProguardFile("proguard-android-optimize.txt"),
                "proguard-rules.pro"
            )
            // 鍵が用意されているときだけ署名（未設定でも configure 時にコケないように）
            val releaseSigning = signingConfigs.getByName("release")
            if (releaseSigning.storeFile != null) {
                signingConfig = releaseSigning
            }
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

    androidResources {
        // ★mozc.data（18.9MB）を圧縮しない。
        // JNI 層が AAsset_getBuffer で **mmap したまま** DataManager に渡すため。
        // 圧縮されていると RAM 上に丸ごと展開されてしまう（= 18.9MB 常駐）。
        // mozc.data はもともとほぼ非圧縮性のデータなので APK サイズの増分は小さい。
        noCompress += "data"
    }

    packaging {
        resources {
            excludes += setOf(
                "META-INF/CONTRIBUTORS.md",
                "META-INF/LICENSE.md",
                "META-INF/NOTICE.md",
            )
        }
        jniLibs {
            // libhechima.so は Mozc + abseil + protobuf を静的に抱えているので大きい。
            // 展開せず APK 内から直接ロードする（インストールサイズを二重にしない）
            useLegacyPackaging = false
        }
    }
}

// Room のスキーマを git 管理するための出力先（KSP の DSL は android {} の外）
ksp {
    arg("room.schemaLocation", "$projectDir/schemas")
    arg("room.incremental", "true")
}

dependencies {
    // Compose BOM
    val composeBom = platform("androidx.compose:compose-bom:2024.12.01")
    implementation(composeBom)

    implementation("androidx.core:core-ktx:1.15.0")
    implementation("androidx.lifecycle:lifecycle-runtime-ktx:2.8.7")
    implementation("androidx.lifecycle:lifecycle-viewmodel-ktx:2.8.7")
    implementation("androidx.activity:activity-compose:1.9.3")
    // IME の InputView で ComposeView をホストするのに必要
    implementation("androidx.savedstate:savedstate-ktx:1.2.1")

    // Compose UI
    implementation("androidx.compose.ui:ui")
    implementation("androidx.compose.ui:ui-graphics")
    implementation("androidx.compose.ui:ui-tooling-preview")
    implementation("androidx.compose.material3:material3")
    implementation("androidx.compose.foundation:foundation")

    // JSON
    implementation("org.jetbrains.kotlinx:kotlinx-serialization-json:1.7.3")

    // Logging（vendored KazumaProject converter が使用）
    implementation("com.jakewharton.timber:timber:5.0.1")

    // Room（ユーザー辞書・学習）
    implementation("androidx.room:room-runtime:2.6.1")
    implementation("androidx.room:room-ktx:2.6.1")
    ksp("androidx.room:room-compiler:2.6.1")

    debugImplementation("androidx.compose.ui:ui-tooling")

    // Unit tests (JVM)
    testImplementation("junit:junit:4.13.2")
}
