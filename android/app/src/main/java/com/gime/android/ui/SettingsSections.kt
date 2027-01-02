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
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.gime.android.R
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
    SectionHeader(stringResource(R.string.modes_header))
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
            stringResource(R.string.modes_at_least_one),
            modifier = Modifier.padding(horizontal = 12.dp, vertical = 4.dp),
            fontSize = 11.sp,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
    }

    // --- 切替順序 ---
    SectionHeader(stringResource(R.string.mode_order_header))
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
                    if (usable(mode)) mode.settingsLabel
                    else stringResource(R.string.mode_not_installed, mode.settingsLabel),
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
            stringResource(R.string.mode_order_note),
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

    SectionHeader(stringResource(R.string.controller_header))
    SectionCard {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 12.dp, vertical = 4.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Column(modifier = Modifier.weight(1f)) {
                Text(stringResource(R.string.swap_dpad_title), color = MaterialTheme.colorScheme.onSurface)
                Text(
                    stringResource(R.string.swap_dpad_note),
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
    SectionHeader(stringResource(R.string.about_header))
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
            Text(stringResource(R.string.app_name), fontWeight = FontWeight.SemiBold)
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
    SectionHeader(stringResource(R.string.licenses_header))
    SectionCard {
        LicenseEntry(
            title = "Mozc",
            subtitle = "BSD-3-Clause / NAIST License / Public Domain — Copyright 2010-2018 Google Inc.",
            body = stringResource(R.string.license_mozc),
            licenseText = null,
        )
        HorizontalDivider()
        // 中国語（簡体）の変換エンジンと辞書。★HanLP は「製品説明に HanLP のリンクと授権を載せる」のが条件
        LicenseEntry(
            title = "PinyinIME（Android Open Source Project）",
            subtitle = "Apache License 2.0 — Copyright 2009 The Android Open Source Project",
            body = stringResource(R.string.license_pinyinime),
            licenseText = null,
        )
        HorizontalDivider()
        LicenseEntry(
            title = "HanLP",
            subtitle = "Apache License 2.0 — https://github.com/hankcs/HanLP",
            body = stringResource(R.string.license_hanlp),
            licenseText = null,
        )
        HorizontalDivider()
        LicenseEntry(
            title = "小麥注音（McBopomofo）",
            subtitle = "MIT License — Copyright (c) 2011-2026 Mengjuei Hsieh et al.",
            body = stringResource(R.string.license_mcbopomofo),
            licenseText = null,
        )
        HorizontalDivider()
        LicenseEntry(
            title = "pinyin-data / phrase-pinyin-data",
            subtitle = "MIT License — Copyright (c) 2016 / 2017 mozillazg",
            body = stringResource(R.string.license_pinyin_data),
            licenseText = null,
        )
        HorizontalDivider()
        LicenseEntry(
            title = "Material Icons",
            subtitle = "Apache License 2.0 — Google",
            body = stringResource(R.string.license_material_icons),
            licenseText = null,
        )
        HorizontalDivider()
        LicenseEntry(
            title = "Jetpack Compose / AndroidX / Kotlin",
            subtitle = "Apache License 2.0",
            body = stringResource(R.string.license_jetpack),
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
