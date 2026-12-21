package com.poixtig.onda.ui.home

import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.grid.LazyGridState
import androidx.compose.runtime.*
import com.poixtig.onda.data.api.BiliFavFolder
import com.poixtig.onda.data.api.BiliLiveArea
import com.poixtig.onda.data.api.BiliPartition
import com.poixtig.onda.data.api.BiliPgcFilterGroup
import com.poixtig.onda.data.api.BiliPgcSearchItem
import com.poixtig.onda.data.api.BiliVideoCard

/** Clean 5-Tab Top Navigation modeled on newBV */
enum class HomeTab(val label: String) {
    HOME("首页"),
    PARTITION("分区"),
    PGC("影视"),
    LIVE("直播"),
    MINE("我的")
}

enum class HomeSubTab(val label: String) {
    RECOMMEND("推荐"),
    POPULAR("热门"),
    DYNAMIC("动态")
}

enum class PgcSubTab(val label: String, val seasonType: Int?) {
    BANGUMI_RANK("番剧榜", null),
    GUOCHUANG_RANK("国创榜", null),
    BANGUMI_INDEX("番剧", 1),
    GUOCHUANG_INDEX("国创", 4),
    MOVIE("电影", 2),
    TV_DRAMA("电视剧", 5),
    DOC("纪录片", 3),
    VARIETY("综艺", 7),
    TIMELINE("时间表", null)
}

enum class MineSubTab(val label: String) {
    HISTORY("观看历史"),
    FAV("我的收藏"),
    FOLLOW_BANGUMI("我的追番"),
    FOLLOW_CINEMA("我的追剧"),
    WATCH_LATER("稍后再看")
}

data class CachedFeed(
    val items: List<BiliVideoCard> = emptyList(),
    val pgcItems: List<BiliPgcSearchItem> = emptyList(),
    val pageNum: Int = 1,
    val hasMore: Boolean = true,
    val dynamicOffset: String = "",
    val historyCursorMax: Long = 0L,
    val historyCursorViewAt: Long = 0L
)

@Stable
class OndaHomeState {
    var activeTab by mutableStateOf(HomeTab.HOME)
    var activeHomeSub by mutableStateOf(HomeSubTab.RECOMMEND)
    var activePgcSub by mutableStateOf(PgcSubTab.BANGUMI_RANK)
    var activePartition by mutableStateOf(BiliPartition.ANIME)
    var activeLiveArea by mutableStateOf(BiliLiveArea.RECOMMEND)
    var activeMineSub by mutableStateOf(MineSubTab.HISTORY)

    var refreshNonce by mutableIntStateOf(1)
    var recommendRefreshOffset by mutableIntStateOf(0)
    var pinnedRecommendFeed: CachedFeed? = null
    var pinnedRecommendUserId: String = ""
    var pageNum by mutableIntStateOf(1)
    var historyCursorMax by mutableLongStateOf(0L)
    var historyCursorViewAt by mutableLongStateOf(0L)
    var dynamicOffset by mutableStateOf("")
    var items by mutableStateOf<List<BiliVideoCard>>(emptyList())
    var pgcItems by mutableStateOf<List<BiliPgcSearchItem>>(emptyList())
    var loading by mutableStateOf(true)
    var loadingMore by mutableStateOf(false)
    var hasMore by mutableStateOf(true)
    var errorMsg by mutableStateOf<String?>(null)
    var loadedKey by mutableStateOf("")
    var lastClickedIndex by mutableIntStateOf(-1)
    val lastClickedIndexByTab = mutableMapOf<String, Int>()

    // Horizontal PGC Filter state
    var pgcFilters by mutableStateOf<Map<String, String>>(emptyMap())
    var pgcFilterGroups by mutableStateOf<List<BiliPgcFilterGroup>>(emptyList())
    var pgcOrder by mutableStateOf("2")
    var expandedFilterField by mutableStateOf<String?>(null)

    var favFolders by mutableStateOf<List<BiliFavFolder>>(emptyList())
    var activeFavId by mutableLongStateOf(0L)

    val tabCache: MutableMap<String, CachedFeed> = java.util.Collections.synchronizedMap(
        object : LinkedHashMap<String, CachedFeed>(32, 0.75f, true) {
            override fun removeEldestEntry(eldest: MutableMap.MutableEntry<String, CachedFeed>?): Boolean = size > 12
        }
    )
    val gridState = LazyGridState()

    fun buildCacheKey(isLoggedIn: Boolean, userId: String = ""): String {
        val filterSig = pgcFilters.entries.sortedBy { it.key }.joinToString(",") { "${it.key}=${it.value}" }
        val acct = if (isLoggedIn) userId.ifBlank { "auth" } else "anon"
        return "${activeTab.name}|${activeHomeSub.name}|${activePgcSub.name}|$filterSig|o=$pgcOrder|p=${activePartition.rid}|l=${activeLiveArea.parentAreaId}|m=${activeMineSub.name}|fav=$activeFavId|$acct"
    }
}

