package com.gime.android.ui

import androidx.compose.animation.animateContentSize
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.gime.android.engine.GamepadInputMode
import com.gime.android.settings.GimeModeSettings

/**
 * 設定の節。メイン画面（`MainScreen.kt`）に縦に並べる（各節が見出し + カードを持つ）。
 *
 * - [ModeSettingsSections]: Start ボタンの言語サイクル（取捨選択トグル + 並び順の上下入替）
 * - [AboutSections]: アプリ情報（バージョン・著作権）+ オープンソースライセンス（展開式）
 *
 * ★言語の設定は `GimeModeSettings`（SharedPreferences）に書くだけ。IME は変更を見張っている
 *   （`GimeModeSettings.observe`）ので、試し打ちの欄にフォーカスがあるままでもすぐ効く。
 */
@Composable
internal fun ModeSettingsSections() {
    val context = LocalContext.current
    val store = remember { GimeModeSettings(context) }
    // 中国語・注音は libgime_pinyin.so とそれぞれの辞書が APK に入っているときだけ選べる
    //（build-pinyin-native.sh を回さずにビルドすると無い）
    val pinyin = com.gime.android.engine.PinyinNative
    val chineseAvailable = remember { pinyin.isAvailable(context, com.gime.android.engine.PinyinNative.Dict.SIMPLIFIED) }
    val zhuyinAvailable = remember { pinyin.isAvailable(context, com.gime.android.engine.PinyinNative.Dict.ZHUYIN) }
    fun usable(mode: GamepadInputMode) = when (mode) {
        GamepadInputMode.CHINESE -> chineseAvailable
        GamepadInputMode.ZHUYIN -> zhuyinAvailable
        else -> true
    }


    // --- Start ボタンの言語切替 ---
    SectionHeader("Start ボタンの言語切替")
    SectionCard {
        GamepadInputMode.entries.filter { usable(it) }.forEach { mode ->
            val isEnabled = store.enabledModes.contains(mode)
            val isLastEnabled = isEnabled && store.enabledModes.size <= 1
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 12.dp, vertical = 4.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Text(
                    mode.settingsLabel,
                    modifier = Modifier.weight(1f),
                    color = MaterialTheme.colorScheme.onSurface,
                )
                Switch(
                    checked = isEnabled,
                    enabled = !isLastEnabled,
                    onCheckedChange = { store.setEnabled(mode, it) },
                )
            }
        }
        Text(
            "少なくとも 1 つのモードは常に有効である必要があります。",
            modifier = Modifier.padding(horizontal = 12.dp, vertical = 4.dp),
            fontSize = 11.sp,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
    }

    // --- 切替順序 ---
    SectionHeader("切替順序")
    SectionCard {
        val enabled = store.enabledModes
        enabled.forEachIndexed { i, mode ->
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 12.dp, vertical = 2.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Text(
                    "${i + 1}.",
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    fontSize = 13.sp,
                    modifier = Modifier.widthIn(min = 24.dp),
                )
                Text(
                    if (usable(mode)) mode.settingsLabel else "${mode.settingsLabel}（この端末には入っていません）",
                    modifier = Modifier.weight(1f),
                    color = MaterialTheme.colorScheme.onSurface,
                )
                IconButton(
                    onClick = { store.moveUp(i) },
                    enabled = i > 0,
                ) {
                    Text("▲", color = if (i > 0) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.onSurfaceVariant)
                }
                IconButton(
                    onClick = { store.moveDown(i) },
                    enabled = i < enabled.size - 1,
                ) {
                    Text("▼", color = if (i < enabled.size - 1) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.onSurfaceVariant)
                }
            }
        }
        Text(
            "Start ボタンは上から順にサイクルします。",
            modifier = Modifier.padding(horizontal = 12.dp, vertical = 4.dp),
            fontSize = 11.sp,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
    }
}

/// コントローラーの持ち方（Joy-Con・Xbox・Pro コン向けの入れ替え）
@Composable
internal fun ControllerSettingsSection() {
    val context = LocalContext.current
    val store = remember { com.gime.android.settings.ControllerSettings(context) }

    SectionHeader("コントローラー")
    SectionCard {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 12.dp, vertical = 4.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Column(modifier = Modifier.weight(1f)) {
                Text("十字キーと左スティックを入れ替える", color = MaterialTheme.colorScheme.onSurface)
                Text(
                    "左スティックで子音の行を選びます。Joy-Con・Xbox・Pro コントローラーのように、" +
                        "左の十字が下にある機種で、行と母音を同じ高さで押せます。",
                    fontSize = 11.sp,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
            Switch(
                checked = store.swapDpadAndLeftStick,
                onCheckedChange = { store.updateSwapDpadAndLeftStick(it) },
            )
        }
    }
}

@Composable
internal fun AboutSections() {
    val context = LocalContext.current

    // --- このアプリについて ---
    SectionHeader("このアプリについて")
    SectionCard {
        val versionLabel = remember(context) {
            runCatching {
                val pkg = context.packageManager.getPackageInfo(context.packageName, 0)
                @Suppress("DEPRECATION")
                val code = pkg.longVersionCode
                "v${pkg.versionName ?: "—"} ($code)"
            }.getOrDefault("v—")
        }
        Column(
            modifier = Modifier.padding(12.dp),
            verticalArrangement = Arrangement.spacedBy(2.dp),
        ) {
            Text("GIME", fontWeight = FontWeight.SemiBold)
            Text(
                versionLabel,
                fontSize = 12.sp,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
            Text(
                "© 2024-2026 Masao Narumi",
                fontSize = 12.sp,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
    }

    // --- オープンソースライセンス ---
    SectionHeader("オープンソースライセンス")
    SectionCard {
        LicenseEntry(
            title = "Mozc",
            subtitle = "BSD-3-Clause / NAIST License / Public Domain — Copyright 2010-2018 Google Inc.",
            body = "日本語かな漢字変換エンジン本体と辞書データ（google/mozc）。エンジンは fcitx5-mozc のビルドを自前でコンパイルし、辞書は mozc.data をそのまま同梱しています。辞書エントリの大部分は NAIST License、一部は Public Domain です。",
            licenseText = null,
        )
        HorizontalDivider()
        // 中国語（簡体）の変換エンジンと辞書。★HanLP は「製品説明に HanLP のリンクと授権を載せる」のが条件
        LicenseEntry(
            title = "PinyinIME（Android Open Source Project）",
            subtitle = "Apache License 2.0 — Copyright 2009 The Android Open Source Project",
            body = "中国語（簡体）のピンイン → 漢字変換エンジンと基本辞書（platform/packages/inputmethods/PinyinIME）。エンジンを自前でコンパイルし、辞書は下の資料の語彙を足して組み直しています。",
            licenseText = null,
        )
        HorizontalDivider()
        LicenseEntry(
            title = "HanLP",
            subtitle = "Apache License 2.0 — https://github.com/hankcs/HanLP",
            body = "中国語辞書の語彙と頻度（CoreNatureDictionary）と、語の読み（pinyin.txt）。",
            licenseText = null,
        )
        HorizontalDivider()
        LicenseEntry(
            title = "小麥注音（McBopomofo）",
            subtitle = "MIT License — Copyright (c) 2011-2026 Mengjuei Hsieh et al.",
            body = "注音（繁體）の辞書の語彙・読み・頻度（openvanilla/McBopomofo の Source/Data）。PinyinIME 用に組み直しています。",
            licenseText = null,
        )
        HorizontalDivider()
        LicenseEntry(
            title = "pinyin-data / phrase-pinyin-data",
            subtitle = "MIT License — Copyright (c) 2016 / 2017 mozillazg",
            body = "中国語辞書の字と語の読み（mozillazg/pinyin-data・mozillazg/phrase-pinyin-data の pinyin.txt）。",
            licenseText = null,
        )
        HorizontalDivider()
        LicenseEntry(
            title = "Material Icons",
            subtitle = "Apache License 2.0 — Google",
            body = "キーボードの帯の歯車（settings）。google/material-design-icons。",
            licenseText = null,
        )
        HorizontalDivider()
        LicenseEntry(
            title = "Jetpack Compose / AndroidX / Kotlin",
            subtitle = "Apache License 2.0",
            body = "UI・ランタイム・標準ライブラリ。Google / JetBrains。",
            licenseText = null,
        )
    }
}

@Composable
internal fun SectionHeader(text: String) {
    Text(
        text = text,
        fontSize = 13.sp,
        fontWeight = FontWeight.SemiBold,
        color = MaterialTheme.colorScheme.primary,
        modifier = Modifier.padding(start = 4.dp),
    )
}

@Composable
internal fun SectionCard(content: @Composable () -> Unit) {
    Column(
        modifier = Modifier
            .fillMaxWidth()
            .background(MaterialTheme.colorScheme.surfaceContainer, RoundedCornerShape(12.dp))
            .padding(vertical = 4.dp),
    ) {
        content()
    }
}

@Composable
private fun LicenseEntry(
    title: String,
    subtitle: String,
    body: String,
    licenseText: String?,
) {
    var expanded by remember { mutableStateOf(false) }
    Column(
        modifier = Modifier
            .fillMaxWidth()
            .animateContentSize()
            .clickable { expanded = !expanded }
            .padding(12.dp),
        verticalArrangement = Arrangement.spacedBy(2.dp),
    ) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Text(
                text = title,
                fontWeight = FontWeight.SemiBold,
                modifier = Modifier.weight(1f),
            )
            Text(
                text = if (expanded) "▼" else "▶",
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                fontSize = 12.sp,
            )
        }
        Text(
            text = subtitle,
            fontSize = 11.sp,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
        if (expanded) {
            Spacer(Modifier.height(4.dp))
            Text(
                text = body,
                fontSize = 12.sp,
                color = MaterialTheme.colorScheme.onSurface,
            )
            if (licenseText != null) {
                Spacer(Modifier.height(6.dp))
                Text(
                    text = licenseText,
                    fontSize = 10.sp,
                    fontFamily = FontFamily.Monospace,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
        }
    }
}
