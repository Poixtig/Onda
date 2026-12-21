package com.poixtig.onda.data.api

import androidx.compose.runtime.Immutable

@Immutable
data class BiliVideoCard(
    val bvid: String,
    val aid: Long = 0L,
    val cid: Long = 0L,
    val title: String,
    val coverUrl: String,
    val authorName: String,
    val authorMid: Long = 0L,
    val durationSec: Long = 0L,
    val viewCount: Long = 0L,
    val danmakuCount: Long = 0L,
    val epId: Long = 0L,
    val seasonId: Long = 0L,
    val isPgc: Boolean = false,
    val pubDate: Long = 0L,
    val isLive: Boolean = false,
    val liveRoomId: Long = 0L,
    val liveAreaName: String = "",
    val progressSec: Long = 0L,
    val watchedCount: Long = 0L,
    val likeCount: Long = 0L
)

@Immutable
data class BiliPageEpisode(
    val cid: Long,
    val page: Int,
    val partTitle: String,
    val durationSec: Long
)

@Immutable
data class BiliVideoDetail(
    val bvid: String,
    val aid: Long,
    val cid: Long,
    val title: String,
    val desc: String,
    val authorName: String,
    val authorMid: Long,
    val likeCount: Long,
    val pages: List<BiliPageEpisode>,
    val pubDate: Long = 0L,
    val viewCount: Long = 0L,
    val danmakuCount: Long = 0L,
    val coinCount: Long = 0L,
    val favCount: Long = 0L,
    val shareCount: Long = 0L,
    val replyCount: Long = 0L,
    val tname: String = "",
    val dimWidth: Int = 0,
    val dimHeight: Int = 0,
    val dimRotate: Int = 0,
    val ugcSeasonTitle: String = "",
    val ugcSeasonEpisodes: List<BiliVideoCard> = emptyList(),
    val isInteractive: Boolean = false
)

@Immutable
data class BiliStreamOption(
    val qn: Int,
    val label: String,
    val videoUrl: String,
    val backupVideoUrls: List<String>,
    val audioUrl: String,
    val backupAudioUrls: List<String>,
    val codecId: Int,
    val isDurlFallback: Boolean = false,
    val bandwidth: Long = 0L,
    val width: Int = 0,
    val height: Int = 0,
    val frameRate: String = "",
    val altVideoUrl: String = "",
    val altCodecId: Int = 0,
    val isLocked: Boolean = false,
    val lockTag: String = ""
) {
    val codecTag: String get() = when (codecId) {
        13 -> "AV1"
        12 -> "HEVC"
        else -> "AVC"
    }
    val displayLabel: String get() = if (isDurlFallback) label else "$label · $codecTag"
}

@Immutable
data class BiliPlayBundle(
    val streams: List<BiliStreamOption>,
    val resumeMs: Long = 0L,
    val opStartMs: Long = 0L,
    val opEndMs: Long = 0L,
    val edStartMs: Long = 0L,
    val edEndMs: Long = 0L
)

@Immutable
data class BiliQrSession(val qrcodeKey: String, val qrUrl: String)

enum class QrPollStatus { WAITING, SCANNED, SUCCESS, EXPIRED, ERROR }
@Immutable
data class BiliQrPollResult(val status: QrPollStatus, val message: String = "")

@Immutable
data class BiliUpProfile(
    val mid: Long,
    val name: String,
    val faceUrl: String,
    val sign: String,
    val fansCount: Long,
    val archiveCount: Long,
    val followingCount: Long = 0L,
    val level: Int = 0,
    val officialTitle: String = ""
)

@Immutable
data class BiliPgcFilterOption(val name: String, val keyword: String)
@Immutable
data class BiliVideoRelation(
    val liked: Boolean = false,
    val coinCount: Int = 0,
    val favoured: Boolean = false
)

@Immutable
data class BiliFavFolderWithState(
    val id: Long,
    val title: String,
    val mediaCount: Int,
    val isFavoured: Boolean
)

@Immutable
data class BiliFavFolder(
    val id: Long,
    val title: String,
    val mediaCount: Int
)

@Immutable
data class BiliCommentEmote(
    val url: String,
    val size: Int = 1
)

@Immutable
data class BiliCommentItem(
    val rpid: Long,
    val uname: String,
    val avatarUrl: String,
    val content: String,
    val likeCount: Long,
    val replyCount: Int,
    val ctimeSec: Long,
    val location: String,
    val isUpLiked: Boolean,
    val emotes: Map<String, BiliCommentEmote> = emptyMap()
)

@Immutable
data class BiliPgcFilterGroup(val field: String, val name: String, val options: List<BiliPgcFilterOption>)

@Immutable
data class BiliPgcSearchItem(
    val seasonId: Long,
    val title: String,
    val coverUrl: String,
    val badge: String,
    val score: String,
    val desc: String,
    val seasonTypeName: String
)

@Immutable
data class BiliPgcEpisode(
    val epId: Long,
    val aid: Long,
    val cid: Long,
    val bvid: String,
    val title: String,
    val longTitle: String,
    val badge: String,
    val coverUrl: String,
    val durationSec: Long = 0L
)

@Immutable
data class BiliPgcSection(
    val id: Long,
    val title: String,
    val episodes: List<BiliPgcEpisode>
)

@Immutable
data class BiliPgcRelatedSeason(
    val seasonId: Long,
    val title: String,
    val badge: String = ""
)

@Immutable
data class BiliPgcSeasonDetail(
    val seasonId: Long,
    val title: String,
    val coverUrl: String,
    val evaluate: String,
    val score: String,
    val statusText: String,
    val episodes: List<BiliPgcEpisode>,
    val sections: List<BiliPgcSection> = emptyList(),
    val seasons: List<BiliPgcRelatedSeason> = emptyList(),
    val isOngoing: Boolean = false,
    val nextTrailer: BiliPgcEpisode? = null,
    val cloudLastEpId: Long = 0L,
    val cloudLastTimeSec: Long = 0L
)

@Immutable
data class BiliUserSearchItem(
    val mid: Long,
    val uname: String,
    val faceUrl: String,
    val fans: Long,
    val videos: Int,
    val usign: String
)

enum class BiliLiveArea(val label: String, val parentAreaId: Int) {
    RECOMMEND("推荐直播", 0),
    FOLLOW("关注直播", -1),
    ONLINE_GAME("网游", 2),
    MOBILE_GAME("手游", 3),
    SINGLE_GAME("单机游戏", 6),
    ENTERTAINMENT("娱乐", 1),
    VIRTUAL("虚拟主播", 9),
    RADIO("电台", 5),
    LIFE("生活", 10),
    KNOWLEDGE("知识", 11),
    MATCH("赛事", 13)
}

enum class BiliPartition(val label: String, val rid: Int) {
    ANIME("动画", 1),
    BANGUMI("番剧", 13),
    GUOCHUANG("国创", 167),
    MUSIC("音乐", 3),
    DANCE("舞蹈", 129),
    GAME("游戏", 4),
    KNOWLEDGE("知识", 36),
    TECH("科技", 188),
    SPORTS("运动", 234),
    CAR("汽车", 223),
    LIFE("生活", 160),
    FOOD("美食", 211),
    ANIMAL("动物圈", 217),
    KICHIKU("鬼畜", 119),
    FASHION("时尚", 155),
    ENT("娱乐", 5),
    MOVIE("影视", 181),
    DOC("纪录片", 177)
}

