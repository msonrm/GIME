package com.gime.android.ui

import android.content.Context
import android.net.Uri
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.lazy.rememberLazyListState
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
import com.gime.android.engine.UserDictionaryFile
import com.gime.android.learn.UserWord
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.ByteArrayOutputStream
import java.io.IOException

/// ユーザー辞書エディタ + 学習履歴リセット画面。
///
/// 実体は Mozc 側（`libhechima.so` の user_dictionary.db / segment.db）。
/// シンプルに一覧表示 + 追加フォーム + ファイルから一括登録 + 個別削除 + 全削除 + 学習リセット。
/// ★効くのは日本語だけ（拼音・注音の学習は PinyinIME が別に持つ）なので、見出しでそう言う。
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

    /// 1 語ずつ登録する欄を開いているか
    var showForm by remember { mutableStateOf(false) }
    val listState = rememberLazyListState()
    /// 「すべて削除」の確認を出しているか（戻せないので、1 回のタップでは消さない）
    var confirmClear by remember { mutableStateOf(false) }

    var importing by remember { mutableStateOf(false) }
    val picker = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        if (uri == null) return@rememberLauncherForActivityResult
        scope.launch {
            importing = true
            status = importFile(context, uri)
            words = HechimaNative.dictList()
            importing = false
        }
    }

    // 初回ロード
    LaunchedEffect(Unit) {
        words = HechimaNative.dictList()
        leftovers = MozcUserDictionary.leftovers(context)
    }

    if (confirmClear) {
        AlertDialog(
            onDismissRequest = { confirmClear = false },
            title = { Text(stringResource(R.string.dictionary_delete_all_title, words.size)) },
            text = { Text(stringResource(R.string.dictionary_delete_all_note)) },
            confirmButton = {
                TextButton(onClick = {
                    confirmClear = false
                    scope.launch {
                        val ok = HechimaNative.dictClear()
                        words = HechimaNative.dictList()
                        status = context.getString(
                            if (ok) R.string.dictionary_all_deleted else R.string.dictionary_delete_failed,
                        )
                    }
                }) {
                    Text(stringResource(R.string.dictionary_delete_all), color = MaterialTheme.colorScheme.error)
                }
            },
            dismissButton = {
                TextButton(onClick = { confirmClear = false }) { Text(stringResource(R.string.cancel)) }
            },
        )
    }

    Column(
        modifier = Modifier
            .fillMaxSize()
            .statusBarsPadding()
            .navigationBarsPadding()
            .displayCutoutPadding()
            .imePadding()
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

        // ★上の部品ごと 1 本で送る。一覧だけを送ると、残りの高さに押し込められて数語しか見えない
        LazyColumn(
            state = listState,
            modifier = Modifier
                .fillMaxWidth()
                .weight(1f),
        ) {
            item(key = "add") {
                Column {
                    // 登録の入口 2 つ。フォームは畳んでおく（開いたままだと一覧が 1〜2 語しか見えない）
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                    ) {
                        OutlinedButton(
                            onClick = { showForm = !showForm },
                            modifier = Modifier.weight(1f),
                            contentPadding = PaddingValues(horizontal = 12.dp, vertical = 8.dp),
                        ) {
                            Text(stringResource(if (showForm) R.string.dictionary_add_close else R.string.dictionary_add_open))
                        }
                        // ★種類を text/* に絞ると、.tsv を「不明な種類」で返すファイルアプリで
                        //   選べなくなるので絞らない（読めなければ件数で分かる）
                        OutlinedButton(
                            onClick = { picker.launch(arrayOf("*/*")) },
                            enabled = !importing,
                            modifier = Modifier.weight(1f),
                            // 既定の余白だと「ファイルから一括登録」が 2 行に折れる
                            contentPadding = PaddingValues(horizontal = 12.dp, vertical = 8.dp),
                        ) {
                            Text(stringResource(if (importing) R.string.dictionary_importing else R.string.dictionary_import))
                        }
                    }
                    Text(
                        stringResource(R.string.dictionary_import_note),
                        fontSize = 11.sp,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                    if (showForm) {
                        Spacer(modifier = Modifier.height(8.dp))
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
                    }
                    Spacer(modifier = Modifier.height(8.dp))
                }
            }
            if (leftovers.isNotEmpty()) {
                item(key = "leftovers") {
                    Column {
                        LeftoverWords(
                            words = leftovers,
                            onFix = { w ->
                                fixing = w
                                reading = w.reading
                                surface = w.word
                                // 直す欄は上にあるので、開いて見える所まで戻す
                                showForm = true
                                scope.launch { listState.animateScrollToItem(0) }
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
                }
            }
            item(key = "header") {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Text(stringResource(R.string.dictionary_registered, words.size), fontSize = 14.sp)
                    TextButton(
                        onClick = { confirmClear = true },
                        enabled = words.isNotEmpty(),
                    ) {
                        Text(stringResource(R.string.dictionary_delete_all), color = MaterialTheme.colorScheme.error)
                    }
                }
            }
            itemsIndexed(words, key = { _, w -> w.index }) { i, w ->
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(start = 4.dp),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Column(modifier = Modifier.weight(1f)) {
                        Text("${w.reading} → ${w.word}", fontSize = 15.sp)
                        Text(
                            posText(w.pos),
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
                // 最後の語の下には引かない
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

/// 一覧に出す品詞。追加フォームに無い品詞（一括登録で入る動詞など）は Mozc の名前をそのまま出す
@Composable
private fun posText(pos: Int): String =
    if (MozcUserDictionary.POS_CHOICES.any { it.second == pos }) {
        stringResource(MozcUserDictionary.posLabel(pos))
    } else {
        UserDictionaryFile.posName(pos) ?: stringResource(MozcUserDictionary.posLabel(pos))
    }

/// 大きすぎるファイル（辞書でないものを選んだ等）は読まない
private const val MAX_IMPORT_BYTES = 8 * 1024 * 1024

/// 受け付けなかった行の番号をいくつまで出すか
private const val SHOWN_LINES = 5

/// 選んだファイルを辞書に入れて、画面に出す結果の文を返す
private suspend fun importFile(context: Context, uri: Uri): String = withContext(Dispatchers.IO) {
    val parsed = try {
        val bytes = context.contentResolver.openInputStream(uri)?.use { input ->
            val out = ByteArrayOutputStream()
            val buf = ByteArray(64 * 1024)
            while (out.size() <= MAX_IMPORT_BYTES) {
                val n = input.read(buf)
                if (n < 0) break
                out.write(buf, 0, n)
            }
            out.toByteArray()
        }
        if (bytes == null || bytes.size > MAX_IMPORT_BYTES) {
            return@withContext context.getString(R.string.dictionary_import_unreadable)
        }
        UserDictionaryFile.parse(bytes)
    } catch (e: IOException) {
        return@withContext context.getString(R.string.dictionary_import_unreadable)
    } catch (e: SecurityException) {
        return@withContext context.getString(R.string.dictionary_import_unreadable)
    }
    if (parsed.entries.isEmpty()) return@withContext context.getString(R.string.dictionary_import_empty)

    val result = HechimaNative.dictImport(UserDictionaryFile.toEngineTsv(parsed.entries))
        ?: return@withContext context.getString(R.string.dictionary_import_failed)
    val skipped = (parsed.malformed + result.invalid.map { parsed.entries[it].line }).sorted()
    buildString {
        append(context.getString(R.string.dictionary_imported, result.added, result.duplicates))
        if (skipped.isNotEmpty()) {
            val lines = skipped.take(SHOWN_LINES).joinToString(", ") + if (skipped.size > SHOWN_LINES) " …" else ""
            append('\n').append(context.getString(R.string.dictionary_import_skipped, skipped.size, lines))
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
