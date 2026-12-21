package com.poixtig.onda.ui.components

import androidx.compose.runtime.Stable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import com.poixtig.onda.data.api.BiliPgcSearchItem
import com.poixtig.onda.data.api.BiliUserSearchItem
import com.poixtig.onda.data.api.BiliVideoCard

enum class SearchFilterTab(val label: String) {
    VIDEO("综合"),
    BANGUMI("番剧"),
    CINEMA("影视"),
    USER("用户"),
    LIVE("直播")
}

enum class SearchSortOrder(val label: String, val apiOrder: String) {
    DEFAULT("综合排序", "totalrank"),
    PUBDATE("新发布", "pubdate"),
    CLICK("播放多", "click"),
    DM("弹幕多", "dm")
}


private val T9_PINYIN_SYLLABLES = listOf(
    "a","ai","an","ang","ao","ba","bai","ban","bang","bao","bei","ben","beng","bi","bian","biao","bie","bin","bing","bo","bu",
    "ca","cai","can","cang","cao","ce","cen","ceng","cha","chai","chan","chang","chao","che","chen","cheng","chi","chong","chou","chu","chua","chuai","chuan","chuang","chui","chun","chuo","ci","cong","cou","cu","cuan","cui","cun","cuo",
    "da","dai","dan","dang","dao","de","dei","den","deng","di","dia","dian","diao","die","ding","diu","dong","dou","du","duan","dui","dun","duo",
    "e","ei","en","eng","er","fa","fan","fang","fei","fen","feng","fo","fou","fu",
    "ga","gai","gan","gang","gao","ge","gei","gen","geng","gong","gou","gu","gua","guai","guan","guang","gui","gun","guo",
    "ha","hai","han","hang","hao","he","hei","hen","heng","hong","hou","hu","hua","huai","huan","huang","hui","hun","huo",
    "ji","jia","jian","jiang","jiao","jie","jin","jing","jiong","jiu","ju","juan","jue","jun",
    "ka","kai","kan","kang","kao","ke","ken","keng","kong","kou","ku","kua","kuai","kuan","kuang","kui","kun","kuo",
    "la","lai","lan","lang","lao","le","lei","leng","li","lia","lian","liang","liao","lie","lin","ling","liu","lo","long","lou","lu","luan","lun","luo","lv","lve",
    "ma","mai","man","mang","mao","me","mei","men","meng","mi","mian","miao","mie","min","ming","miu","mo","mou","mu",
    "na","nai","nan","nang","nao","ne","nei","nen","neng","ni","nian","niang","niao","nie","nin","ning","niu","nong","nou","nu","nuan","nuo","nv","nve",
    "o","ou","pa","pai","pan","pang","pao","pei","pen","peng","pi","pian","piao","pie","pin","ping","po","pou","pu",
    "qi","qia","qian","qiang","qiao","qie","qin","qing","qiong","qiu","qu","quan","que","qun",
    "ran","rang","rao","re","ren","reng","ri","rong","rou","ru","rua","ruan","rui","run","ruo",
    "sa","sai","san","sang","sao","se","sen","seng","sha","shai","shan","shang","shao","she","shei","shen","sheng","shi","shou","shu","shua","shuai","shuan","shuang","shui","shun","shuo","si","song","sou","su","suan","sui","sun","suo",
    "ta","tai","tan","tang","tao","te","tei","teng","ti","tian","tiao","tie","ting","tong","tou","tu","tuan","tui","tun","tuo",
    "wa","wai","wan","wang","wei","wen","weng","wo","wu",
    "xi","xia","xian","xiang","xiao","xie","xin","xing","xiong","xiu","xu","xuan","xue","xun",
    "ya","yan","yang","yao","ye","yi","yin","ying","yo","yong","you","yu","yuan","yue","yun",
    "za","zai","zan","zang","zao","ze","zei","zen","zeng","zha","zhai","zhan","zhang","zhao","zhe","zhei","zhen","zheng","zhi","zhong","zhou","zhu","zhua","zhuai","zhuan","zhuang","zhui","zhun","zhuo","zi","zong","zou","zu","zuan","zui","zun","zuo"
)

private fun charToT9Digit(c: Char): Char = when (c.lowercaseChar()) {
    'a','b','c' -> '2'
    'd','e','f' -> '3'
    'g','h','i' -> '4'
    'j','k','l' -> '5'
    'm','n','o' -> '6'
    'p','q','r','s' -> '7'
    't','u','v' -> '8'
    'w','x','y','z' -> '9'
    else -> c
}

private val T9_SYLLABLE_PAIRS: List<Pair<String, String>> by lazy {
    T9_PINYIN_SYLLABLES.map { syl ->
        val code = buildString(syl.length) {
            for (c in syl) append(charToT9Digit(c))
        }
        syl to code
    }
}

private val T9_SYLLABLE_CODES: Map<String, List<String>> by lazy {
    T9_SYLLABLE_PAIRS.groupBy({ it.second }, { it.first })
}

internal fun decodeT9PinyinCandidates(digits: String, limit: Int = 5): List<String> {
    if (digits.isBlank() || digits.any { it !in '2'..'9' }) return emptyList()
    val maxCollect = limit * 3
    val results = LinkedHashSet<String>()
    val deadPos = BooleanArray(digits.length + 1)
    fun dfs(pos: Int, acc: String) {
        if (results.size >= maxCollect || deadPos[pos]) return
        if (pos == digits.length) {
            results.add(acc)
            return
        }
        val before = results.size
        val maxLen = minOf(6, digits.length - pos)
        for (len in maxLen downTo 1) {
            val sub = digits.substring(pos, pos + len)
            val exact = T9_SYLLABLE_CODES[sub]
            if (exact != null) {
                for (syl in exact.take(2)) {
                    dfs(pos + len, acc + syl)
                }
            }
        }
        // Prefix match at the tail so partial typing (e.g. "fa" -> "32") still yields live suggestions
        if (results.isEmpty() && pos < digits.length) {
            val rem = digits.substring(pos)
            val prefMatches = ArrayList<String>(3)
            for ((syl, code) in T9_SYLLABLE_PAIRS) {
                if (code.startsWith(rem)) {
                    prefMatches.add(syl)
                    if (prefMatches.size >= 3) break
                }
            }
            if (prefMatches.isNotEmpty()) {
                for (m in prefMatches) results.add(acc + m.take(rem.length))
            } else if (acc.isNotEmpty()) {
                val fallback = buildString(rem.length) {
                    for (d in rem) {
                        append(when (d) { '2'->'a';'3'->'d';'4'->'g';'5'->'j';'6'->'m';'7'->'p';'8'->'t';else->'w' })
                    }
                }
                results.add(acc + fallback)
            }
        }
        if (acc.isNotEmpty() && results.size == before && results.size < maxCollect) {
            deadPos[pos] = true
        }
    }
    dfs(0, "")
    return results.take(limit)
}

@Stable
class OndaSearchState {
    var query by mutableStateOf("")
    var showResultScreen by mutableStateOf(false)
    var filterTab by mutableStateOf(SearchFilterTab.VIDEO)
    var sortOrder by mutableStateOf(SearchSortOrder.DEFAULT)
    var activeSearchKw by mutableStateOf("")
    var videoResults by mutableStateOf<List<BiliVideoCard>>(emptyList())
    var pgcResults by mutableStateOf<List<BiliPgcSearchItem>>(emptyList())
    var userResults by mutableStateOf<List<BiliUserSearchItem>>(emptyList())
    var liveResults by mutableStateOf<List<BiliVideoCard>>(emptyList())
    var searchPage by mutableIntStateOf(1)
    var searchHasMore by mutableStateOf(true)
    var lastClickedIndex by mutableIntStateOf(-1)
    val gridState = androidx.compose.foundation.lazy.grid.LazyGridState()
}

