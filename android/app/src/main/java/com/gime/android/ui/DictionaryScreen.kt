package com.gime.android.ui

import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.gime.android.R
import com.gime.android.engine.HechimaNative
import com.gime.android.engine.JapaneseConverter
import com.gime.android.engine.MozcUserDictionary
import com.gime.android.learn.UserWord
import kotlinx.coroutines.launch

/// ユーザー辞書エディタ + 学習履歴リセット画面。
///
/// 実体は Mozc 側（`libhechima.so` の user_dictionary.db / segment.db）。
/// シンプルに一覧表示 + 追加フォーム + 個別削除 + 全削除 + 学習リセット。
/// 旧エンジンの辞書から移せなかった語があれば、よみを直して登録し直せるように並べる。
@Composable
fun DictionaryScreen(
    converter: JapaneseConverter,
    onClose: () -> Unit,
) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    /// 旧辞書から移せなかった語（よみを Mozc が受け付けない）。普段は空で、節ごと出ない
    var leftovers by remember { mutableStateOf<List<UserWord>>(emptyList()) }
    /// 入力欄へ写して直している語。登録できたら旧辞書から片付ける
    var fixing by remember { mutableStateOf<UserWord?>(null) }
    var words by remember { mutableStateOf<List<HechimaNative.DictEntry>>(emptyList()) }
    var reading by remember { mutableStateOf("") }
    var surface by remember { mutableStateOf("") }
    var pos by remember { mutableStateOf(MozcUserDictionary.POS_CHOICES.first().second) }
    var showPosMenu by remember { mutableStateOf(false) }
    var status by remember { mutableStateOf<String?>(null) }

    // 初回ロード
    LaunchedEffect(Unit) {
        words = HechimaNative.dictList()
        leftovers = MozcUserDictionary.leftovers(context)
    }

    Column(
        modifier = Modifier
            .fillMaxSize()
            .statusBarsPadding()
            .navigationBarsPadding()
            .padding(16.dp),
    ) {
        // ヘッダー
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Text(text = stringResource(R.string.dictionary_title), style = MaterialTheme.typography.headlineSmall)
            TextButton(onClick = onClose) {
                Text(stringResource(R.string.close))
            }
        }

        Spacer(modifier = Modifier.height(12.dp))

        // 追加フォーム
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .border(1.dp, MaterialTheme.colorScheme.outline, RoundedCornerShape(8.dp))
                .padding(12.dp),
        ) {
            Text(stringResource(R.string.dictionary_add_header), fontSize = 14.sp, color = MaterialTheme.colorScheme.onSurface)
            Spacer(modifier = Modifier.height(8.dp))
            SimpleField(label = stringResource(R.string.dictionary_reading_label), value = reading, onChange = { reading = it })
            Spacer(modifier = Modifier.height(6.dp))
            SimpleField(label = stringResource(R.string.dictionary_word_label), value = surface, onChange = { surface = it })
            Spacer(modifier = Modifier.height(6.dp))
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text(stringResource(R.string.dictionary_pos_label), fontSize = 13.sp)
                Box {
                    TextButton(onClick = { showPosMenu = true }) {
                        Text(stringResource(MozcUserDictionary.posLabel(pos)))
                    }
                    DropdownMenu(
                        expanded = showPosMenu,
                        onDismissRequest = { showPosMenu = false },
                    ) {
                        MozcUserDictionary.POS_CHOICES.forEach { (label, value) ->
                            DropdownMenuItem(
                                text = { Text(stringResource(label)) },
                                onClick = {
                                    pos = value
                                    showPosMenu = false
                                },
                            )
                        }
                    }
                }
            }
            Spacer(modifier = Modifier.height(8.dp))
            Button(
                enabled = reading.isNotBlank() && surface.isNotBlank(),
                onClick = {
                    val r = reading.trim()
                    val s = surface.trim()
                    val p = pos
                    scope.launch {
                        // よみは Mozc 純正の規則で検証される（かな + 英数字は可、漢字等は拒否）
                        val ok = HechimaNative.dictAdd(r, s, p)
                        words = HechimaNative.dictList()
                        status = if (ok) {
                            // 直していた語が登録できたら、旧辞書の側を片付ける
                            fixing?.takeIf { it.word == s }?.let {
                                MozcUserDictionary.discardLeftover(context, it)
                                leftovers = MozcUserDictionary.leftovers(context)
                            }
                            fixing = null
                            reading = ""
                            surface = ""
                            context.getString(R.string.dictionary_added, r, s)
                        } else {
                            context.getString(R.string.dictionary_add_failed)
                        }
                    }
                },
            ) {
                Text(stringResource(R.string.dictionary_add))
            }
        }

        Spacer(modifier = Modifier.height(12.dp))

        if (leftovers.isNotEmpty()) {
            LeftoverWords(
                words = leftovers,
                onFix = { w ->
                    fixing = w
                    reading = w.reading
                    surface = w.word
                    status = context.getString(R.string.leftover_fix_hint)
                },
                onDiscard = { w ->
                    scope.launch {
                        MozcUserDictionary.discardLeftover(context, w)
                        if (fixing?.id == w.id) fixing = null
                        leftovers = MozcUserDictionary.leftovers(context)
                        status = context.getString(R.string.dictionary_deleted, w.reading)
                    }
                },
            )
            Spacer(modifier = Modifier.height(12.dp))
        }

        // 一覧
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Text(stringResource(R.string.dictionary_registered, words.size), fontSize = 14.sp)
            TextButton(
                onClick = {
                    scope.launch {
                        // ★index は一覧の位置なので、消すたびに前へ詰まる。後ろから消す
                        for (i in words.indices.reversed()) HechimaNative.dictRemove(i)
                        words = HechimaNative.dictList()
                        status = context.getString(R.string.dictionary_all_deleted)
                    }
                },
                enabled = words.isNotEmpty(),
            ) {
                Text(stringResource(R.string.dictionary_delete_all), color = MaterialTheme.colorScheme.error)
            }
        }

        LazyColumn(
            modifier = Modifier
                .fillMaxWidth()
                .weight(1f)
                .border(1.dp, MaterialTheme.colorScheme.outlineVariant, RoundedCornerShape(6.dp)),
        ) {
            itemsIndexed(words, key = { _, w -> w.index }) { i, w ->
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(horizontal = 12.dp, vertical = 8.dp),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Column(modifier = Modifier.weight(1f)) {
                        Text("${w.reading} → ${w.word}", fontSize = 15.sp)
                        Text(
                            stringResource(MozcUserDictionary.posLabel(w.pos)),
                            fontSize = 11.sp,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                    }
                    TextButton(onClick = {
                        scope.launch {
                            HechimaNative.dictRemove(w.index)
                            words = HechimaNative.dictList()
                            status = context.getString(R.string.dictionary_deleted, w.reading)
                        }
                    }) { Text(stringResource(R.string.dictionary_delete), color = MaterialTheme.colorScheme.error) }
                }
                // 最後の語の下には引かない（枠の余りが、切れた行のように見える）
                if (i < words.lastIndex) HorizontalDivider()
            }
        }

        Spacer(modifier = Modifier.height(12.dp))

        // 学習履歴リセット
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .border(1.dp, MaterialTheme.colorScheme.outline, RoundedCornerShape(8.dp))
                .padding(12.dp),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Column(modifier = Modifier.weight(1f)) {
                Text(stringResource(R.string.learning_header), fontSize = 14.sp)
                Text(
                    stringResource(R.string.learning_note),
                    fontSize = 11.sp,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
            TextButton(onClick = {
                scope.launch {
                    // ★ファイルを消すだけでは効かない（エンジンが在メモリ状態を持っていて
                    //   次の Sync で書き戻す）。Mozc の ClearUserHistory を通す
                    status = if (converter.clearLearning()) {
                        context.getString(R.string.learning_cleared)
                    } else {
                        context.getString(R.string.learning_clear_failed)
                    }
                }
            }) {
                Text(stringResource(R.string.learning_reset), color = MaterialTheme.colorScheme.error)
            }
        }

        status?.let { msg ->
            Spacer(modifier = Modifier.height(8.dp))
            Text(msg, fontSize = 12.sp, color = MaterialTheme.colorScheme.tertiary)
        }
    }
}

/// 旧辞書から移せなかった語。数が多くても画面を占めないよう、高さを抑えて中で送る
@Composable
private fun LeftoverWords(
    words: List<UserWord>,
    onFix: (UserWord) -> Unit,
    onDiscard: (UserWord) -> Unit,
) {
    Text(stringResource(R.string.leftover_header, words.size), fontSize = 14.sp)
    Text(
        stringResource(R.string.leftover_note),
        fontSize = 11.sp,
        color = MaterialTheme.colorScheme.onSurfaceVariant,
    )
    Spacer(modifier = Modifier.height(4.dp))
    LazyColumn(
        modifier = Modifier
            .fillMaxWidth()
            .heightIn(max = 160.dp)
            .border(1.dp, MaterialTheme.colorScheme.outlineVariant, RoundedCornerShape(6.dp)),
    ) {
        items(words, key = { it.id }) { w ->
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 12.dp, vertical = 4.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Text("${w.reading} → ${w.word}", fontSize = 15.sp, modifier = Modifier.weight(1f))
                TextButton(onClick = { onFix(w) }) { Text(stringResource(R.string.leftover_fix)) }
                TextButton(onClick = { onDiscard(w) }) {
                    Text(stringResource(R.string.dictionary_delete), color = MaterialTheme.colorScheme.error)
                }
            }
        }
    }
}

@Composable
private fun SimpleField(label: String, value: String, onChange: (String) -> Unit) {
    Column {
        Text(label, fontSize = 12.sp, color = MaterialTheme.colorScheme.onSurfaceVariant)
        BasicTextField(
            value = value,
            onValueChange = onChange,
            textStyle = TextStyle(fontSize = 16.sp, color = MaterialTheme.colorScheme.onSurface),
            cursorBrush = androidx.compose.ui.graphics.SolidColor(MaterialTheme.colorScheme.primary),
            modifier = Modifier
                .fillMaxWidth()
                .background(MaterialTheme.colorScheme.surfaceContainerLow, RoundedCornerShape(4.dp))
                .padding(8.dp),
        )
    }
}
