package com.poixtig.onda.ui.player

import com.poixtig.onda.data.api.*

import android.view.KeyEvent
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.focusable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusProperties
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.input.key.KeyEventType
import androidx.compose.ui.input.key.onPreviewKeyEvent
import androidx.compose.ui.input.key.type
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.tv.material3.ExperimentalTvMaterial3Api
import androidx.tv.material3.Text
import com.poixtig.onda.OndaApp
import com.poixtig.onda.data.api.BiliFavFolderWithState
import com.poixtig.onda.ui.components.OndaFocusPill
import com.poixtig.onda.ui.components.OndaInlineWaveLoader
import com.poixtig.onda.ui.theme.LocalOndaPalette
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch

@OptIn(ExperimentalTvMaterial3Api::class)
@Composable
fun OndaCoinDialog(
    currentCoins: Int,
    onConfirm: (multiply: Int, selectLike: Boolean) -> Unit,
    onDismiss: () -> Unit
) {
    val p = LocalOndaPalette.current
    val firstFocus = remember { FocusRequester() }
    var alsoLike by remember { mutableStateOf(true) }

    LaunchedEffect(Unit) {
        delay(50)
        runCatching { firstFocus.requestFocus() }
    }

    Dialog(
        onDismissRequest = onDismiss,
        properties = DialogProperties(usePlatformDefaultWidth = false, dismissOnClickOutside = false)
    ) {
    Box(
        Modifier.fillMaxSize()
            .background(Color(0xB805060A))
            .onPreviewKeyEvent { ev ->
                if (ev.type == KeyEventType.KeyDown && ev.nativeKeyEvent.keyCode == KeyEvent.KEYCODE_BACK) {
                    onDismiss(); true
                } else false
            },
        contentAlignment = Alignment.Center
    ) {
        Column(
            Modifier.width(420.dp)
                .background(Color(0xF5161922), RoundedCornerShape(20.dp))
                .border(1.dp, Color(0x2AFFFFFF), RoundedCornerShape(20.dp))
                .padding(24.dp),
            horizontalAlignment = Alignment.CenterHorizontally,
            verticalArrangement = Arrangement.spacedBy(16.dp)
        ) {
            Text("给 UP 主投上硬币", color = Color(0xFFE4E7ED), fontSize = 18.sp, fontWeight = FontWeight.Bold)
            if (currentCoins > 0) {
                Text("当前已投 $currentCoins 枚硬币（最多 2 枚）", color = p.pink, fontSize = 12.sp)
            }
            Row(Modifier.fillMaxWidth().focusProperties { up = FocusRequester.Cancel }, horizontalArrangement = Arrangement.spacedBy(14.dp)) {
                CoinChoiceCard(
                    title = "投 1 枚硬币",
                    subtitle = "表达支持",
                    modifier = Modifier.weight(1f).focusRequester(firstFocus)
                ) { onConfirm(1, alsoLike) }
                if (currentCoins < 1) {
                    CoinChoiceCard(
                        title = "投 2 枚硬币",
                        subtitle = "超级认可",
                        modifier = Modifier.weight(1f)
                    ) { onConfirm(2, alsoLike) }
                } else {
                    Box(
                        Modifier.weight(1f)
                            .background(Color(0x0DFFFFFF), RoundedCornerShape(14.dp))
                            .border(1.dp, Color(0x18FFFFFF), RoundedCornerShape(14.dp))
                            .padding(vertical = 18.dp, horizontal = 12.dp),
                        contentAlignment = Alignment.Center
                    ) {
                        Column(horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.spacedBy(6.dp)) {
                            Text("投 2 枚硬币", color = Color(0x55FFFFFF), fontSize = 15.sp, fontWeight = FontWeight.Bold)
                            Text("最多再投 1 枚", color = Color(0x44FFFFFF), fontSize = 12.sp)
                        }
                    }
                }
            }
            Row(Modifier.fillMaxWidth().focusProperties { down = FocusRequester.Cancel }, horizontalArrangement = Arrangement.SpaceBetween, verticalAlignment = Alignment.CenterVertically) {
                OndaFocusPill(
                    label = if (alsoLike) "☑ 同时点赞" else "☐ 同时点赞",
                    active = alsoLike
                ) { alsoLike = !alsoLike }
                OndaFocusPill("取消") { onDismiss() }
            }
        }
    }
    }
}

@OptIn(ExperimentalTvMaterial3Api::class)
@Composable
private fun CoinChoiceCard(title: String, subtitle: String, modifier: Modifier = Modifier, onClick: () -> Unit) {
    val p = LocalOndaPalette.current
    var focused by remember { mutableStateOf(false) }
    Column(
        modifier
            .onFocusChanged { focused = it.isFocused }
            .focusable()
            .onPreviewKeyEvent { ev ->
                if (ev.type == KeyEventType.KeyDown && ev.nativeKeyEvent.repeatCount == 0 && (ev.nativeKeyEvent.keyCode == KeyEvent.KEYCODE_DPAD_CENTER || ev.nativeKeyEvent.keyCode == KeyEvent.KEYCODE_ENTER)) {
                    onClick(); true
                } else false
            }
            .background(if (focused) p.pink.copy(alpha = 0.22f) else Color(0x18FFFFFF), RoundedCornerShape(14.dp))
            .border(if (focused) 2.dp else 1.dp, if (focused) p.pink else Color(0x28FFFFFF), RoundedCornerShape(14.dp))
            .padding(vertical = 18.dp, horizontal = 12.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.spacedBy(6.dp)
    ) {
        Text(title, color = if (focused) Color(0xFFE4E7ED) else Color(0xEEFFFFFF), fontSize = 15.sp, fontWeight = FontWeight.Bold)
        Text(subtitle, color = if (focused) p.pink else Color(0x99FFFFFF), fontSize = 12.sp)
    }
}

@OptIn(ExperimentalTvMaterial3Api::class)
@Composable
fun OndaFavPickerDialog(
    app: OndaApp,
    aid: Long,
    onSaved: (isFavouredNow: Boolean, message: String) -> Unit,
    onDismiss: () -> Unit
) {
    val p = LocalOndaPalette.current
    val scope = rememberCoroutineScope()
    val firstFocus = remember { FocusRequester() }
    val cancelFocus = remember { FocusRequester() }

    var folders by remember { mutableStateOf<List<BiliFavFolderWithState>>(emptyList()) }
    var initialSelected by remember { mutableStateOf<Set<Long>>(emptySet()) }
    var selected by remember { mutableStateOf<Set<Long>>(emptySet()) }
    var loading by remember { mutableStateOf(true) }
    var saving by remember { mutableStateOf(false) }
    var loadErr by remember { mutableStateOf<String?>(null) }
    var saveErr by remember { mutableStateOf<String?>(null) }
    var retryNonce by remember { mutableIntStateOf(0) }

    LaunchedEffect(aid, retryNonce) {
        loading = true; loadErr = null; saveErr = null
        app.apiClient.fetchFavFoldersForVideo(aid)
            .onSuccess { list ->
                folders = list
                val init = list.filter { it.isFavoured }.map { it.id }.toSet()
                initialSelected = init
                selected = init
            }
            .onFailure { loadErr = it.message ?: "获取收藏夹失败" }
        loading = false
        delay(60)
        if (folders.isNotEmpty()) runCatching { firstFocus.requestFocus() }
        else runCatching { cancelFocus.requestFocus() }
    }

    Dialog(
        onDismissRequest = { if (!saving) onDismiss() },
        properties = DialogProperties(usePlatformDefaultWidth = false, dismissOnClickOutside = false, dismissOnBackPress = !saving)
    ) {
    Box(
        Modifier.fillMaxSize()
            .background(Color(0xB805060A))
            .onPreviewKeyEvent { ev ->
                if (ev.type == KeyEventType.KeyDown && ev.nativeKeyEvent.keyCode == KeyEvent.KEYCODE_BACK) {
                    if (!saving) onDismiss()
                    true
                } else false
            },
        contentAlignment = Alignment.Center
    ) {
        Column(
            Modifier.width(460.dp).heightIn(max = 440.dp)
                .background(Color(0xF5161922), RoundedCornerShape(20.dp))
                .border(1.dp, Color(0x2AFFFFFF), RoundedCornerShape(20.dp))
                .padding(22.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp)
        ) {
            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween, verticalAlignment = Alignment.CenterVertically) {
                Text("选择收藏夹", color = Color(0xFFE4E7ED), fontSize = 18.sp, fontWeight = FontWeight.Bold)
                Text("按确认键勾选 / 取消", color = Color(0x99FFFFFF), fontSize = 12.sp)
            }
            Box(Modifier.fillMaxWidth().height(1.dp).background(Color(0x22FFFFFF)))

            when {
                loading -> Box(Modifier.fillMaxWidth().height(160.dp), contentAlignment = Alignment.Center) {
                    OndaInlineWaveLoader("正在拉取收藏夹列表")
                }
                !loadErr.isNullOrBlank() -> Box(Modifier.fillMaxWidth().height(140.dp), contentAlignment = Alignment.Center) {
                    Column(horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.spacedBy(12.dp)) {
                        Text(loadErr!!, color = Color(0xCCFFFFFF), fontSize = 14.sp)
                        OndaFocusPill("重试", active = true) { retryNonce++ }
                    }
                }
                folders.isEmpty() -> Box(Modifier.fillMaxWidth().height(140.dp), contentAlignment = Alignment.Center) {
                    Text("暂无可用收藏夹", color = Color(0xBBFFFFFF), fontSize = 14.sp)
                }
                else -> {
                    LazyColumn(
                        Modifier.fillMaxWidth().weight(1f, fill = false).heightIn(max = 240.dp),
                        verticalArrangement = Arrangement.spacedBy(8.dp)
                    ) {
                        itemsIndexed(folders, key = { idx, f -> "fav_${f.id}_$idx" }) { idx, f ->
                            val checked = f.id in selected
                            var focused by remember { mutableStateOf(false) }
                            Row(
                                Modifier.fillMaxWidth()
                                    .let { if (idx == 0) it.focusRequester(firstFocus) else it }
                                    .onFocusChanged { focused = it.isFocused }
                                    .focusable()
                                    .onPreviewKeyEvent { ev ->
                                        if (ev.type == KeyEventType.KeyDown && ev.nativeKeyEvent.repeatCount == 0 && (ev.nativeKeyEvent.keyCode == KeyEvent.KEYCODE_DPAD_CENTER || ev.nativeKeyEvent.keyCode == KeyEvent.KEYCODE_ENTER)) {
                                            if (!saving) {
                                                saveErr = null
                                                selected = if (checked) selected - f.id else selected + f.id
                                            }
                                            true
                                        } else false
                                    }
                                    .background(if (focused) Color(0x2EFFFFFF) else Color(0x14FFFFFF), RoundedCornerShape(10.dp))
                                    .border(if (focused) 1.5.dp else 1.dp, if (focused) p.pink else Color(0x20FFFFFF), RoundedCornerShape(10.dp))
                                    .padding(horizontal = 14.dp, vertical = 10.dp),
                                horizontalArrangement = Arrangement.SpaceBetween,
                                verticalAlignment = Alignment.CenterVertically
                            ) {
                                Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(10.dp), modifier = Modifier.weight(1f)) {
                                    Text(if (checked) "☑" else "☐", color = if (checked) p.pink else Color(0x99FFFFFF), fontSize = 16.sp)
                                    Text(f.title, color = Color(0xFFE4E7ED), fontSize = 14.sp, fontWeight = FontWeight.Medium, maxLines = 1, overflow = TextOverflow.Ellipsis)
                                }
                                Text("${f.mediaCount} 个内容", color = Color(0x99FFFFFF), fontSize = 12.sp)
                            }
                        }
                    }
                }
            }

            if (!saveErr.isNullOrBlank()) {
                Text(saveErr!!, color = Color(0xFFFF8A8A), fontSize = 12.sp, maxLines = 2, overflow = TextOverflow.Ellipsis)
            }

            Row(Modifier.fillMaxWidth().focusProperties { down = FocusRequester.Cancel }, horizontalArrangement = Arrangement.End, verticalAlignment = Alignment.CenterVertically) {
                OndaFocusPill("取消", modifier = Modifier.focusRequester(cancelFocus)) { if (!saving) onDismiss() }
                Spacer(Modifier.width(10.dp))
                if (folders.isNotEmpty()) {
                    OndaFocusPill(if (saving) "保存中..." else "确认保存", active = true) {
                        if (saving) return@OndaFocusPill
                        val addIds = (selected - initialSelected).toList()
                        val delIds = (initialSelected - selected).toList()
                        if (addIds.isEmpty() && delIds.isEmpty()) {
                            onDismiss()
                            return@OndaFocusPill
                        }
                        saving = true
                        saveErr = null
                        scope.launch {
                            app.apiClient.updateVideoFavorites(aid, addIds, delIds)
                                .onSuccess {
                                    val nowFav = selected.isNotEmpty()
                                    val msg = when {
                                        addIds.isNotEmpty() && delIds.isEmpty() -> "已收藏到 ${addIds.size} 个收藏夹"
                                        delIds.isNotEmpty() && addIds.isEmpty() -> if (nowFav) "已移出 ${delIds.size} 个收藏夹" else "已取消收藏"
                                        else -> "已更新收藏夹"
                                    }
                                    onSaved(nowFav, msg)
                                }
                                .onFailure { e ->
                                    saveErr = e.message ?: "保存收藏失败，请重试"
                                    saving = false
                                }
                        }
                    }
                }
            }
        }
    }
    }
}
