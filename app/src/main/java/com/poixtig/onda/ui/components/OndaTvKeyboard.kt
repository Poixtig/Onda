package com.poixtig.onda.ui.components

import android.content.Context
import android.view.KeyEvent
import android.view.inputmethod.InputMethodManager
import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.core.Spring
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.spring
import androidx.compose.animation.core.tween
import androidx.compose.animation.expandVertically
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.scaleIn
import androidx.compose.animation.scaleOut
import androidx.compose.animation.shrinkVertically
import androidx.compose.animation.togetherWith
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.focusable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.shadow
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.input.key.KeyEventType
import androidx.compose.ui.input.key.onPreviewKeyEvent
import androidx.compose.ui.input.key.type
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.tv.material3.ExperimentalTvMaterial3Api
import androidx.tv.material3.Text
import com.poixtig.onda.ui.theme.LocalOndaPalette
import kotlinx.coroutines.delay

internal fun applyOndaPinyinCandidate(currentQuery: String, candidate: String): String {
    val trimmed = currentQuery.trimEnd()
    val cutIdx = trimmed.indexOfLast { it !in 'a'..'z' && it !in 'A'..'Z' }
    val prefix = if (cutIdx >= 0) trimmed.substring(0, cutIdx + 1) else ""
    return (prefix + candidate).take(32)
}

/**
 * Scope-isolated Apple tvOS Search Keyboard panel for Onda.
 * Typing only recomposes this panel, with silky spring keycaps,
 * AnimatedContent 9-key/full-keyboard switch, animated Cross-Wheel picker,
 * and a dedicated animated Pinyin Candidate Bar that returns focus to the keyboard after selection.
 */
@OptIn(ExperimentalTvMaterial3Api::class)
@Composable
internal fun OndaTvKeyboardPanel(
    query: String,
    pinyinCandidates: List<String>,
    imeMode: Boolean,
    useNineKey: Boolean,
    crossWheelKey: Pair<String, String>?,
    lastWheelDigit: String,
    searchBtnFocus: FocusRequester,
    crossWheelFocus: FocusRequester,
    nineKeyFocusMap: MutableMap<String, FocusRequester>,
    onQueryChange: (String) -> Unit,
    onToggleNineKey: () -> Unit,
    onEnterIme: () -> Unit,
    onExitIme: () -> Unit,
    onDoSearch: (String?) -> Unit,
    onOpenCrossWheel: (String, String) -> Unit,
    onCloseCrossWheel: () -> Unit,
    onCommitCandidate: (String) -> Unit,
    onDismiss: () -> Unit
) {
    val p = LocalOndaPalette.current
    val fullKeyFirstFocus = remember { FocusRequester() }
    val curQuery by rememberUpdatedState(query)
    val curOnQueryChange by rememberUpdatedState(onQueryChange)
    val curOnDoSearch by rememberUpdatedState(onDoSearch)
    val curOnExitIme by rememberUpdatedState(onExitIme)

    Box(
        Modifier.fillMaxHeight().fillMaxWidth(0.37f)
            .background(if (p.isDark) Color(0xEB12141B) else p.surface, RoundedCornerShape(24.dp))
            .border(0.75.dp, if (p.isDark) Color(0x1EFFFFFF) else p.border, RoundedCornerShape(24.dp))
            .padding(16.dp)
    ) {
        Column(Modifier.fillMaxSize(), verticalArrangement = Arrangement.spacedBy(9.dp)) {
            Row(
                Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.SpaceBetween
            ) {
                Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    OndaLittleTvLogo(size = 20.dp, tint = p.pink)
                    Text("搜索 B 站内容", color = p.textPrimary, fontSize = 16.sp, fontWeight = FontWeight.Bold)
                }
                OndaFocusPill(if (useNineKey) "全键盘" else "九宫格") { onToggleNineKey() }
            }

            if (imeMode) {
                val isDarkTheme = p.isDark
                Box(
                    Modifier.fillMaxWidth()
                        .background(p.surfaceElevated, RoundedCornerShape(12.dp))
                        .border(1.5.dp, Color(0xFFE4E7ED), RoundedCornerShape(12.dp))
                        .padding(horizontal = 10.dp, vertical = 4.dp)
                ) {
                    AndroidView(
                        factory = { c ->
                            android.widget.EditText(c).apply {
                                setText(curQuery)
                                setSelection(text?.length ?: 0)
                                hint = "输入关键词，按搜索/回车开始"
                                setSingleLine(true)
                                filters = arrayOf(android.text.InputFilter.LengthFilter(32))
                                textSize = 14f
                                setTextColor(if (isDarkTheme) android.graphics.Color.WHITE else android.graphics.Color.parseColor("#141518"))
                                setHintTextColor(android.graphics.Color.parseColor("#8892A4"))
                                background = null
                                includeFontPadding = false
                                setPadding(4, 0, 4, 0)
                                gravity = android.view.Gravity.CENTER_VERTICAL
                                imeOptions = android.view.inputmethod.EditorInfo.IME_ACTION_SEARCH or android.view.inputmethod.EditorInfo.IME_FLAG_NO_EXTRACT_UI
                                addTextChangedListener(object : android.text.TextWatcher {
                                    override fun beforeTextChanged(s: CharSequence?, start: Int, count: Int, after: Int) {}
                                    override fun onTextChanged(s: CharSequence?, start: Int, before: Int, count: Int) {
                                        val v = s?.toString().orEmpty().take(32)
                                        if (v != curQuery) curOnQueryChange(v)
                                    }
                                    override fun afterTextChanged(s: android.text.Editable?) {}
                                })
                                setOnEditorActionListener { _, actionId, event ->
                                    if (actionId == android.view.inputmethod.EditorInfo.IME_ACTION_SEARCH ||
                                        actionId == android.view.inputmethod.EditorInfo.IME_ACTION_DONE ||
                                        (event != null && event.keyCode == KeyEvent.KEYCODE_ENTER && event.action == KeyEvent.ACTION_DOWN)
                                    ) {
                                        curOnDoSearch(text?.toString()); true
                                    } else false
                                }
                                setOnKeyListener { _, keyCode, event ->
                                    if (event.action == KeyEvent.ACTION_DOWN && keyCode == KeyEvent.KEYCODE_DPAD_DOWN) {
                                        curOnExitIme(); true
                                    } else false
                                }
                                post {
                                    requestFocus()
                                    val imm = c.getSystemService(Context.INPUT_METHOD_SERVICE) as? InputMethodManager
                                    imm?.showSoftInput(this, InputMethodManager.SHOW_IMPLICIT)
                                }
                            }
                        },
                        update = { et ->
                            if (et.text?.toString() != query) {
                                et.setText(query)
                                val safePos = query.length.coerceIn(0, et.text?.length ?: 0)
                                runCatching { et.setSelection(safePos) }
                            }
                        },
                        modifier = Modifier.fillMaxWidth().height(40.dp)
                    )
                }
            } else {
                var boxFocused by remember { mutableStateOf(false) }
                Box(
                    Modifier.fillMaxWidth()
                        .background(if (boxFocused) (if (p.isDark) Color(0xFFEBEBF0) else p.accent) else if (p.isDark) Color(0x16FFFFFF) else p.surfaceElevated, RoundedCornerShape(12.dp))
                        .onFocusChanged { boxFocused = it.isFocused }
                        .focusable()
                        .onPreviewKeyEvent { ev ->
                            if (ev.type == KeyEventType.KeyDown && ev.nativeKeyEvent.repeatCount == 0 && (ev.nativeKeyEvent.keyCode == KeyEvent.KEYCODE_DPAD_CENTER || ev.nativeKeyEvent.keyCode == KeyEvent.KEYCODE_ENTER)) {
                                onEnterIme(); true
                            } else false
                        }
                        .padding(horizontal = 12.dp, vertical = 10.dp)
                ) {
                    Text(
                        text = if (query.isBlank()) "输首字母如 FRXXZ 或右侧扫码" else query,
                        color = if (boxFocused) (if (p.isDark) Color(0xFF0E1015) else p.focusText) else if (query.isBlank()) p.textSecondary else p.textPrimary,
                        fontSize = 13.5.sp,
                        fontWeight = if (query.isNotBlank()) FontWeight.Medium else FontWeight.Normal,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis
                    )
                }
            }

            // Spacious Animated Pinyin Candidate Bar directly above the keyboard
            AnimatedVisibility(
                visible = query.isNotBlank() && pinyinCandidates.isNotEmpty(),
                enter = fadeIn(tween(150)) + expandVertically(tween(180)),
                exit = fadeOut(tween(100)) + shrinkVertically(tween(140))
            ) {
                LazyRow(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(7.dp)
                ) {
                    items(pinyinCandidates.size, key = { "${pinyinCandidates[it]}_$it" }) { idx ->
                        val word = pinyinCandidates[idx]
                        OndaCandidateChip(word, p.isDark) {
                            onCommitCandidate(word)
                            runCatching {
                                if (useNineKey) nineKeyFocusMap[lastWheelDigit.ifBlank { "2" }]?.requestFocus()
                                else fullKeyFirstFocus.requestFocus()
                            }
                        }
                    }
                }
            }

            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(7.dp)) {
                OndaFocusPill("搜索", active = true, modifier = Modifier.weight(1.1f).focusRequester(searchBtnFocus)) {
                    if (query.isBlank()) onEnterIme() else onDoSearch(query)
                }
                OndaFocusPill("退格", modifier = Modifier.weight(0.9f)) {
                    if (query.isNotEmpty()) onQueryChange(query.dropLast(1))
                }
                OndaFocusPill("清空", modifier = Modifier.weight(0.9f)) {
                    onQueryChange("")
                }
            }

            // Smooth Apple tvOS animated switch between 9-Key and Full Keyboard
            AnimatedContent(
                targetState = useNineKey,
                transitionSpec = {
                    (fadeIn(tween(180)) + scaleIn(initialScale = 0.96f, animationSpec = tween(180))) togetherWith
                        (fadeOut(tween(120)) + scaleOut(targetScale = 0.97f, animationSpec = tween(120)))
                },
                modifier = Modifier.fillMaxWidth().weight(1f),
                label = "onda_kbd_mode"
            ) { isNine ->
                if (isNine) {
                    val wheelRows = remember {
                        listOf(
                            listOf("1" to "", "2" to "ABC", "3" to "DEF"),
                            listOf("4" to "GHI", "5" to "JKL", "6" to "MNO"),
                            listOf("7" to "PQRS", "8" to "TUV", "9" to "WXYZ"),
                            listOf("0" to "", "退格" to "DEL", "清空" to "CLR")
                        )
                    }
                    Column(Modifier.fillMaxSize(), verticalArrangement = Arrangement.spacedBy(7.dp)) {
                        wheelRows.forEach { rKeys ->
                            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(7.dp)) {
                                rKeys.forEach { (digit, letters) ->
                                    val req = remember(digit) { nineKeyFocusMap.getOrPut(digit) { FocusRequester() } }
                                    OndaTvOsKeyCap(
                                        primary = digit,
                                        secondary = letters,
                                        height = 50.dp,
                                        isDark = p.isDark,
                                        modifier = Modifier.weight(1f).focusRequester(req)
                                    ) {
                                        when (digit) {
                                            "退格" -> if (query.isNotEmpty()) onQueryChange(query.dropLast(1))
                                            "清空" -> onQueryChange("")
                                            "1", "0" -> if (query.length < 32) onQueryChange(query + digit)
                                            else -> onOpenCrossWheel(digit, letters)
                                        }
                                    }
                                }
                            }
                        }
                    }
                } else {
                    val qwertyRows = remember {
                        listOf(
                            listOf("A", "B", "C", "D", "E", "F"),
                            listOf("G", "H", "I", "J", "K", "L"),
                            listOf("M", "N", "O", "P", "Q", "R"),
                            listOf("S", "T", "U", "V", "W", "X"),
                            listOf("Y", "Z", "1", "2", "3", "4"),
                            listOf("5", "6", "7", "8", "9", "0")
                        )
                    }
                    Column(Modifier.fillMaxSize(), verticalArrangement = Arrangement.spacedBy(5.dp)) {
                        qwertyRows.forEachIndexed { rIdx, rKeys ->
                            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(5.dp)) {
                                rKeys.forEachIndexed { cIdx, k ->
                                    val mod = if (rIdx == 0 && cIdx == 0) Modifier.weight(1f).focusRequester(fullKeyFirstFocus) else Modifier.weight(1f)
                                    OndaTvOsKeyCap(primary = k, secondary = "", height = 34.dp, isDark = p.isDark, modifier = mod) {
                                        if (query.length < 32) onQueryChange(query + k)
                                    }
                                }
                            }
                        }
                    }
                }
            }
            OndaFocusPill("返回首页", modifier = Modifier.fillMaxWidth()) { onDismiss() }
        }

        // Animated Apple tvOS Cross-Wheel Letter Picker
        AnimatedVisibility(
            visible = crossWheelKey != null,
            enter = fadeIn(tween(140)) + scaleIn(initialScale = 0.90f, animationSpec = spring(Spring.DampingRatioNoBouncy, Spring.StiffnessMedium)),
            exit = fadeOut(tween(100)) + scaleOut(targetScale = 0.92f, animationSpec = tween(100)),
            modifier = Modifier.fillMaxSize()
        ) {
            val cw = crossWheelKey ?: return@AnimatedVisibility
            val (digit, letters) = cw
            val lUp = letters.getOrNull(0)?.toString().orEmpty()
            val lLeft = letters.getOrNull(1)?.toString().orEmpty()
            val lRight = letters.getOrNull(2)?.toString().orEmpty()
            val lDown = letters.getOrNull(3)?.toString().orEmpty()
            LaunchedEffect(cw) {
                delay(20)
                runCatching { crossWheelFocus.requestFocus() }
            }
            Box(
                Modifier.fillMaxSize()
                    .background(Color(0xBF090B10), RoundedCornerShape(18.dp))
                    .focusRequester(crossWheelFocus)
                    .focusable()
                    .onPreviewKeyEvent { ev ->
                        if (ev.type == KeyEventType.KeyDown) {
                            if (ev.nativeKeyEvent.repeatCount == 0) {
                                val picked = when (ev.nativeKeyEvent.keyCode) {
                                    KeyEvent.KEYCODE_DPAD_UP -> lUp
                                    KeyEvent.KEYCODE_DPAD_LEFT -> lLeft
                                    KeyEvent.KEYCODE_DPAD_RIGHT -> lRight
                                    KeyEvent.KEYCODE_DPAD_DOWN -> lDown
                                    KeyEvent.KEYCODE_DPAD_CENTER, KeyEvent.KEYCODE_ENTER -> digit
                                    KeyEvent.KEYCODE_BACK -> {
                                        runCatching { nineKeyFocusMap[digit]?.requestFocus() }
                                        onCloseCrossWheel()
                                        return@onPreviewKeyEvent true
                                    }
                                    else -> ""
                                }
                                if (picked.isNotBlank()) {
                                    if (query.length < 32) onQueryChange(query + picked)
                                    runCatching { nineKeyFocusMap[digit]?.requestFocus() }
                                    onCloseCrossWheel()
                                }
                            }
                            true
                        } else false
                    },
                contentAlignment = Alignment.Center
            ) {
                Column(
                    Modifier
                        .background(Color(0xF51A1D26), RoundedCornerShape(22.dp))
                        .border(0.75.dp, Color(0x33FFFFFF), RoundedCornerShape(22.dp))
                        .padding(18.dp),
                    horizontalAlignment = Alignment.CenterHorizontally,
                    verticalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    Text("方向键选字母 · 确认输 $digit", color = Color(0xBBFFFFFF), fontSize = 12.sp)
                    OndaWheelBubble(lUp)
                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = Alignment.CenterVertically) {
                        OndaWheelBubble(lLeft)
                        Box(
                            Modifier.size(46.dp)
                                .background(Color(0x28FFFFFF), RoundedCornerShape(12.dp))
                                .border(1.dp, Color(0x66FFFFFF), RoundedCornerShape(12.dp)),
                            contentAlignment = Alignment.Center
                        ) {
                            Text(digit, color = Color(0xFFE4E7ED), fontSize = 16.sp, fontWeight = FontWeight.Bold)
                        }
                        OndaWheelBubble(lRight)
                    }
                    if (lDown.isNotBlank()) OndaWheelBubble(lDown)
                }
            }
        }
    }
}

@OptIn(ExperimentalTvMaterial3Api::class)
@Composable
private fun OndaWheelBubble(letter: String) {
    Box(
        Modifier.size(46.dp).background(Color(0xFFEBEFF5), RoundedCornerShape(12.dp)),
        contentAlignment = Alignment.Center
    ) {
        Text(letter, color = Color(0xFF0E1015), fontSize = 17.sp, fontWeight = FontWeight.Bold)
    }
}

@OptIn(ExperimentalTvMaterial3Api::class)
@Composable
private fun OndaTvOsKeyCap(
    primary: String,
    secondary: String,
    height: Dp,
    isDark: Boolean,
    modifier: Modifier = Modifier,
    onClick: () -> Unit
) {
    var focused by remember { mutableStateOf(false) }
    val scale by animateFloatAsState(
        if (focused) 1.08f else 1f,
        spring(Spring.DampingRatioNoBouncy, Spring.StiffnessMedium),
        label = "onda_keycap_sc"
    )
    Box(
        modifier = modifier.height(height)
            .graphicsLayer(scaleX = scale, scaleY = scale)
            .shadow(if (focused && !isDark) 4.dp else 0.dp, RoundedCornerShape(10.dp))
            .background(if (focused) (if (isDark) Color(0xFFEBEBF0) else Color(0xFF0095D4)) else if (isDark) Color(0x16FFFFFF) else Color(0x14000000), RoundedCornerShape(10.dp))
            .onFocusChanged { focused = it.isFocused }.focusable()
            .onPreviewKeyEvent { ev ->
                if (ev.type == KeyEventType.KeyDown && ev.nativeKeyEvent.repeatCount == 0 && (ev.nativeKeyEvent.keyCode == KeyEvent.KEYCODE_DPAD_CENTER || ev.nativeKeyEvent.keyCode == KeyEvent.KEYCODE_ENTER)) {
                    onClick(); true
                } else false
            },
        contentAlignment = Alignment.Center
    ) {
        Column(horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.Center) {
            Text(
                primary,
                color = if (focused) (if (isDark) Color(0xFF0E1015) else Color(0xFFF2F6FA)) else if (isDark) Color(0xFFE4E7ED) else Color(0xFF161B22),
                fontSize = if (secondary.isNotBlank()) 15.sp else 13.5.sp,
                fontWeight = FontWeight.Bold
            )
            if (secondary.isNotBlank()) {
                Text(
                    secondary,
                    color = if (focused) (if (isDark) Color(0xFF4A5060) else Color(0xCCF2F6FA)) else if (isDark) Color(0x88FFFFFF) else Color(0x88161B22),
                    fontSize = 12.sp,
                    fontWeight = FontWeight.Medium
                )
            }
        }
    }
}

@OptIn(ExperimentalTvMaterial3Api::class)
@Composable
private fun OndaCandidateChip(word: String, isDark: Boolean, onClick: () -> Unit) {
    var focused by remember { mutableStateOf(false) }
    val scale by animateFloatAsState(
        if (focused) 1.08f else 1f,
        spring(Spring.DampingRatioNoBouncy, Spring.StiffnessMedium),
        label = "onda_cand_sc"
    )
    Box(
        Modifier
            .graphicsLayer(scaleX = scale, scaleY = scale)
            .shadow(if (focused && !isDark) 4.dp else 0.dp, RoundedCornerShape(999.dp))
            .background(if (focused) (if (isDark) Color(0xFFEBEBF0) else Color(0xFF0095D4)) else if (isDark) Color(0x24FFFFFF) else Color(0x18000000), RoundedCornerShape(999.dp))
            .onFocusChanged { focused = it.isFocused }.focusable()
            .onPreviewKeyEvent { ev ->
                if (ev.type == KeyEventType.KeyDown && ev.nativeKeyEvent.repeatCount == 0 && (ev.nativeKeyEvent.keyCode == KeyEvent.KEYCODE_DPAD_CENTER || ev.nativeKeyEvent.keyCode == KeyEvent.KEYCODE_ENTER)) {
                    onClick(); true
                } else false
            }
            .padding(horizontal = 13.dp, vertical = 6.dp),
        contentAlignment = Alignment.Center
    ) {
        Text(
            word,
            color = if (focused) (if (isDark) Color(0xFF0E1015) else Color(0xFFF2F6FA)) else if (isDark) Color(0xFFE4E7ED) else Color(0xFF161B22),
            fontSize = 13.sp,
            fontWeight = if (focused) FontWeight.Bold else FontWeight.Medium,
            maxLines = 1
        )
    }
}
