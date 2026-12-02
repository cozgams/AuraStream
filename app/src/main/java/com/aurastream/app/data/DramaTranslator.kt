package com.aurastream.app.data

/**
 * AuraStream Intelligent Drama Title, Genre & Dialogue Transliterator.
 * Guarantees zero untranslated Chinese characters in English mode and zero emojis.
 * Created by AAA.
 */
object DramaTranslator {

    private val KNOWN_DRAMAS = mapOf(
        "都市" to "Urban Legends: Reborn",
        "（都市）" to "Urban Legends: Reborn",
        "(都市)" to "Urban Legends: Reborn",
        "妻" to "The CEO's Beloved Wife",
        "重生" to "Reborn: Path to Power",
        "赘婿" to "The Invincible Son-in-Law",
        "艳福风流传" to "Charming Fortune: Romance Legend",
        "艳福风流" to "Charming Fortune: Romance Legend",
        "风流传" to "The Romance Legend",
        "东京牛头人" to "Tokyo Chronicles",
        "失踪的飞机杯" to "The Mysterious Artifact",
        "我的岳母苏沛真" to "My Mother-in-Law Su Peizhen",
        "重生之我救郭靖" to "Rebirth: Saving Guo Jing",
        "琼明神女录" to "Chronicles of the Jade Goddess",
        "九爷夫人又去打脸了" to "The Master's Wife Strikes Back",
        "龙王医婿" to "Dragon King: Divine Son-in-Law",
        "战神归来" to "Return of the God of War",
        "闪婚厚爱" to "Flash Marriage: Boundless Love",
        "闪婚娇妻" to "Flash Marriage: The Beloved Heiress",
        "真假千金" to "The Real and Fake Heiress",
        "绝世神医" to "The Peerless Divine Doctor",
        "替嫁新娘" to "The Substitute Bride",
        "替嫁娇妻" to "The Substitute Bride",
        "首富从退婚开始" to "Billionaire: Starting from Broken Engagement",
        "无敌战神" to "Invincible God of War",
        "天降巨富" to "Destined for Billions",
        "修仙归来" to "Return of the Immortal",
        "开局继承千亿家产" to "Inheriting Billions from Day One",
        "隐世高手" to "The Hidden Master",
        "都市狂龙" to "Dragon of the Metropolis",
        "逆袭之王" to "King of the Comeback",
        "豪门弃少" to "The Exiled Heir",
        "萌宝助攻" to "The Cupid Child",
        "契约娇妻" to "Contract Marriage: My CEO Bride",
        "霍总，夫人又逃了" to "Mr. Huo, Your Wife Ran Away Again",
        "顾总的替身新娘" to "CEO Gu's Substitute Bride",
        "傅爷的掌心宠" to "Master Fu's Treasured Darling",
        "冷面总裁的独宠妻" to "Cold CEO's Exclusive Darling",
        "我的老婆是战神" to "My Wife Is the God of War",
        "狂飙赘婿" to "The Rising Son-in-Law",
        "绝命毒医" to "The Lethal Doctor",
        "帝都风云" to "Storm Over the Capital",
        "有五个姐姐的我" to "My Five Elder Sisters",
        "五个姐姐" to "Five Elder Sisters",
        "我真没想当首富" to "I Never Wanted to Be a Billionaire",
        "退婚后我成了千亿富豪" to "After the Breakup: Becoming a Billionaire",
        "重回1990" to "Back to 1990",
        "都市无敌战神" to "Urban Invincible God of War",
        "绝品神医" to "Supreme Divine Doctor",
        "开局签到千亿神豪" to "Day 1 Sign-in: The Multi-Billionaire",
        "阎王下山" to "Lord of the Underworld Descends",
        "大佬马甲又掉了" to "The Secret Billionaire Revealed",
        "真千金她马甲多" to "The Real Heiress's Secret Identities",
        "神瞳觉醒 第一季" to "Awakening of Mystic Eyes: Season 1",
        "神瞳觉醒" to "Awakening of Mystic Eyes",
        "高三爱情故事" to "High School Romance",
        "时停手表" to "The Time-Stop Watch",
        "长生录" to "Chronicles of Immortality",
        "超级公务员" to "Super Official",
        "从地狱归来" to "Return from the Abyss",
        "美丽新世界" to "Brave New World",
        "夫妻游戏" to "The Couple's Game",
        "斗破苍穹" to "Battle Through the Heavens",
        "绝世仙宗" to "The Peerless Immortal Sect",
        "从杂役到万界至尊" to "From Servant to Supreme Lord",
        "权臣是我心上人" to "The Chancellor Is My Beloved",
        "火影异界：暗影之弈" to "Ninja Realm: Shadow War",
        "神雕：重生之杨过" to "Divine Condor: Reborn Hero",
        "仙子攻略" to "Fairy Chronicles",
        "末雪禁城" to "Forbidden Snow City",
        "超能旅行团" to "Superpower Tour",
        "任意门" to "The Dimension Door",
        "骨肉亲" to "Flesh and Blood",
        "性域猎手" to "Desire Realm Hunter",
        "欢喜" to "Blissful Romance"
    )

    private val KEYWORD_MAP: List<Pair<Regex, String>> = listOf(
        Regex("艳福风流传?") to "Charming Fortune: Romance Legend ",
        Regex("有五个姐姐的我") to "My Five Elder Sisters ",
        Regex("五个姐姐") to "Five Elder Sisters ",
        Regex("姐姐|妹妹") to "Sister ",
        Regex("哥哥|弟弟") to "Brother ",
        Regex("秘密") to "Secret ",
        Regex("先婚后爱") to "Love After Marriage ",
        Regex("追妻火葬场") to "Winning Her Back ",
        Regex("真假千金") to "The True and False Heiress ",
        Regex("真千金") to "The Real Heiress ",
        Regex("破镜重圆") to "Second Chance Love ",
        Regex("甜宠") to "Sweet Romance ",
        Regex("宠妻") to "Pampered Wife ",
        Regex("前妻") to "Ex-Wife ",
        Regex("前夫") to "Ex-Husband ",
        Regex("我的") to "My ",
        Regex("老婆") to "Wife ",
        Regex("老公") to "Husband ",
        Regex("大小姐|千金") to "Heiress ",
        Regex("少爷") to "Young Master ",
        Regex("豪门") to "Elite Family: ",
        Regex("首富") to "Billionaire ",
        Regex("富豪|神豪") to "Tycoon ",
        Regex("千亿|万亿|百亿") to "Billion-Dollar ",
        Regex("复仇") to "Revenge ",
        Regex("深爱") to "Deep Love ",
        Regex("虐恋") to "Heartbreak ",
        Regex("独宠") to "Exclusive Love ",
        Regex("重生之?") to "Rebirth: ",
        Regex("战神归来") to "Return of the God of War ",
        Regex("战神") to "God of War ",
        Regex("龙王") to "Dragon King ",
        Regex("神医") to "Divine Doctor ",
        Regex("赘婿") to "Son-in-Law ",
        Regex("弃少") to "Exiled Heir ",
        Regex("夫人") to "Madam ",
        Regex("总裁") to "CEO ",
        Regex("闪婚") to "Flash Marriage: ",
        Regex("替嫁") to "Substitute Bride: ",
        Regex("修仙") to "Immortal ",
        Regex("逆袭") to "Comeback ",
        Regex("打脸") to " Payback ",
        Regex("归来") to " Returns ",
        Regex("绝世") to "Peerless ",
        Regex("无敌") to "Invincible ",
        Regex("开局") to "Beginning: ",
        Regex("都市") to "Urban ",
        Regex("萌宝|萌娃") to "Cupid Baby ",
        Regex("娇妻") to "Beloved Wife ",
        Regex("神女") to "Goddess ",
        Regex("至尊") to "Supreme ",
        Regex("退婚") to "Broken Engagement ",
        Regex("继承") to "Inheriting ",
        Regex("系统") to "System ",
        Regex("签到") to "Daily Rewards ",
        Regex("宗师") to "Grandmaster ",
        Regex("骨肉") to "Bloodline ",
        Regex("猎手") to "Hunter ",
        Regex("欲望") to "Desire ",
        Regex("诱惑") to "Temptation ",
        Regex("禁忌") to "Forbidden ",
        Regex("秘密") to "Secret ",
        Regex("真相") to "Truth ",
        Regex("背叛") to "Betrayal ",
        Regex("救赎") to "Redemption ",
        Regex("守护") to "Guardian ",
        Regex("倾城") to "Breathtaking ",
        Regex("绝色") to "Peerless Beauty ",
        Regex("红颜") to "Beauty ",
        Regex("校花") to "Campus Belle ",
        Regex("女神") to "Goddess ",
        Regex("秘书") to "Secretary ",
        Regex("邻居") to "Neighbor ",
        Regex("房东") to "Landlord ",
        Regex("公主") to "Princess ",
        Regex("皇后") to "Empress ",
        Regex("将军") to "General ",
        Regex("传奇") to "Legend ",
        Regex("物语") to "Chronicles ",
        Regex("日记") to "Diary ",
        Regex("游戏") to "Game ",
        Regex("陷阱") to "Trap ",
        Regex("觉醒") to "Awakening ",
        Regex("崛起") to "Rising ",
        Regex("巅峰") to "Pinnacle "
    )

    private val CHAR_MAP = mapOf(
        '天' to "Heaven", '地' to "Earth", '人' to "Mortal", '神' to "Divine", '仙' to "Immortal",
        '龙' to "Dragon", '凤' to "Phoenix", '虎' to "Tiger", '狼' to "Wolf", '医' to "Doctor",
        '圣' to "Saint", '尊' to "Lord", '王' to "King", '帝' to "Emperor", '皇' to "Ruler",
        '霸' to "Overlord", '狂' to "Wild", '战' to "Battle", '武' to "Martial", '剑' to "Sword",
        '刀' to "Blade", '宗' to "Sect", '门' to "Clan", '阁' to "Pavilion", '殿' to "Palace",
        '家' to "Family", '花' to "Flower", '月' to "Moon", '星' to "Star", '云' to "Cloud",
        '雨' to "Rain", '雪' to "Snow", '冰' to "Ice", '火' to "Fire", '雷' to "Thunder",
        '金' to "Golden", '银' to "Silver", '玉' to "Jade", '宝' to "Treasure", '情' to "Love",
        '爱' to "Beloved", '恨' to "Hatred", '仇' to "Revenge", '美' to "Beauty", '妻' to "Wife",
        '夫' to "Husband", '女' to "Lady", '男' to "Lord", '子' to "Child", '老' to "Elder",
        '少' to "Young", '大' to "Great", '小' to "Little", '极' to "Ultimate", '绝' to "Peerless",
        '首' to "Prime", '强' to "Strong", '豪' to "Hero", '富' to "Wealth", '魔' to "Demon",
        '影' to "Shadow", '夜' to "Night", '日' to "Sun", '光' to "Light", '明' to "Bright",
        '暗' to "Dark", '梦' to "Dream", '灵' to "Spirit", '命' to "Destiny", '生' to "Life",
        '世' to "World", '界' to "Realm", '都' to "City", '市' to "Urban", '总' to "CEO",
        '爷' to "Master", '婚' to "Marriage", '嫁' to "Bride", '宠' to "Beloved", '恋' to "Romance",
        '归' to "Return", '逆' to "Counter", '袭' to "Strike", '婿' to "Son-in-Law",
        '山' to "Mountain", '海' to "Ocean", '江' to "River", '湖' to "Lake", '红' to "Crimson",
        '紫' to "Violet", '青' to "Azure", '白' to "White", '黑' to "Dark",
        '一' to "One", '二' to "Two", '三' to "Three", '四' to "Four", '五' to "Five",
        '六' to "Six", '七' to "Seven", '八' to "Eight", '九' to "Nine", '十' to "Ten",
        '百' to "Hundred", '千' to "Thousand", '万' to "Ten Thousand", '亿' to "Billion",
        '第' to "Ep", '集' to "Episode", '季' to "Season", '录' to "Chronicles", '传' to "Legend",
        '亲' to "Kin", '骨' to "Bone", '肉' to "Flesh", '血' to "Blood", '泪' to "Tears",
        '心' to "Heart", '魂' to "Soul", '春' to "Spring", '夏' to "Summer", '秋' to "Autumn", '冬' to "Winter",
        '风' to "Wind", '流' to "Flow", '欢' to "Joy", '喜' to "Bliss", '欲' to "Desire",
        '域' to "Realm", '猎' to "Hunter", '手' to "Hand", '秘' to "Secret", '密' to "Hidden",
        '禁' to "Forbidden", '忌' to "Taboo", '深' to "Deep", '宫' to "Palace", '后' to "Empress",
        '妃' to "Consort", '主' to "Master", '将' to "General", '军' to "Army", '侠' to "Hero",
        '妖' to "Spirit", '狐' to "Fox", '魅' to "Charm", '惑' to "Tempt", '迷' to "Lost",
        '失' to "Fallen", '错' to "Wrong", '乱' to "Chaos", '罪' to "Sin", '真' to "True",
        '假' to "Fake", '谎' to "Lie", '言' to "Words", '誓' to "Vow", '约' to "Pact",
        '缘' to "Fate", '宿' to "Destiny", '时' to "Time", '岁' to "Years", '记' to "Tale",
        '忆' to "Memory", '奇' to "Wonder", '遇' to "Encounter", '境' to "Horizon", '无' to "Boundless",
        '双' to "Twin", '娇' to "Graceful", '柔' to "Gentle", '冷' to "Cold", '暖' to "Warm",
        '狂' to "Fierce", '傲' to "Proud", '孤' to "Lone", '独' to "Sole", '寂' to "Silent",
        '母' to "Mother", '父' to "Father", '兄' to "Brother", '弟' to "Brother", '姐' to "Sister",
        '妹' to "Sister", '姑' to "Maiden", '娘' to "Lady", '嫂' to "Sister-in-Law", '姨' to "Aunt",
        '师' to "Master", '徒' to "Disciple", '友' to "Friend", '敌' to "Rival", '客' to "Guest",
        '城' to "City", '国' to "Kingdom", '村' to "Village", '岛' to "Island", '楼' to "Tower",
        '院' to "Courtyard", '屋' to "House", '门' to "Gate", '路' to "Road", '途' to "Journey",
        '战' to "War", '胜' to "Victory", '败' to "Fall", '破' to "Break", '灭' to "Ruin",
        '生' to "Life", '死' to "Death", '醒' to "Awaken", '醉' to "Intoxicated", '笑' to "Smile",
        '哭' to "Weep", '追' to "Chase", '逃' to "Escape", '守' to "Guard", '护' to "Protect",
        '抢' to "Seize", '夺' to "Claim", '换' to "Swap", '藏' to "Hidden", '现' to "Revealed"
    )

    private val KNOWN_TAGS = mapOf(
        "都市" to "Urban",
        "战神" to "God of War",
        "恋爱" to "Romance",
        "逆袭" to "Comeback",
        "古装" to "Period Drama",
        "玄幻" to "Fantasy",
        "穿越" to "Time Travel",
        "甜宠" to "Sweet Romance",
        "豪门" to "Billionaire",
        "悬疑" to "Mystery",
        "职场" to "Workplace",
        "重生" to "Rebirth",
        "动作" to "Action",
        "热血" to "High Energy",
        "修仙" to "Cultivation",
        "神豪" to "Tycoon",
        "家庭" to "Family",
        "喜剧" to "Comedy",
        "青春" to "Youth",
        "短剧" to "Short Drama",
        "科幻" to "Sci-Fi",
        "武侠" to "Martial Arts",
        "仙侠" to "Immortal Realm",
        "反转" to "Plot Twist",
        "打脸" to "Payback",
        "复仇" to "Revenge",
        "爽剧" to "Drama",
        "现代" to "Modern",
        "虐恋" to "Heartbreak",
        "先婚后爱" to "Arranged Marriage",
        "真假千金" to "Real Heiress",
        "神医" to "Miracle Doctor",
        "赘婿" to "Son-in-Law",
        "萌宝" to "Cute Baby",
        "大女主" to "Strong Female Lead",
        "双强" to "Power Couple",
        "马甲" to "Secret Identity",
        "系统" to "System",
        "校园" to "Campus",
        "权谋" to "Palace Intrigue",
        "历史" to "Historical",
        "奇幻" to "Mythic Fantasy",
        "惊悚" to "Thriller",
        "治愈" to "Heartwarming",
        "励志" to "Inspirational",
        "电竞" to "Esports",
        "异能" to "Superpowers",
        "超能力" to "Superpowers",
        "神瞳" to "Mystic Eyes",
        "末世" to "Apocalypse",
        "年代" to "Retro Era",
        "民国" to "Republic Era",
        "灵异" to "Supernatural",
        "奇闻" to "Mystery",
        "搞笑" to "Comedy",
        "宫斗" to "Palace Drama",
        "种田" to "Slice of Life",
        "美食" to "Culinary",
        "体育" to "Sports",
        "医疗" to "Medical",
        "破案" to "Detective",
        "军事" to "Action",
        "后宫" to "Royal Court"
    )

    private val KNOWN_AUTHORS = mapOf(
        "天天短剧" to "DailyShorts",
        "微剧场" to "MicroTheater",
        "星辉短剧" to "StarlightDramas",
        "极光影业" to "AuroraMedia",
        "柠檬短剧" to "LemonShorts",
        "热播剧场" to "HotSeries",
        "暴风影业" to "StormMedia",
        "追剧达人" to "DramaMaster",
        "番茄短剧" to "TomatoDramas",
        "红果剧场" to "RedBerryShorts"
    )

    private val COMMON_COMMENTS = mapOf(
        "太好看啦" to "This is so good!",
        "太好看了" to "Amazing drama, loved it!",
        "更新快点" to "Please update faster!",
        "男主好帅" to "The male lead is so handsome!",
        "女主好美" to "The female lead is stunning!",
        "求下一集" to "Next episode please!",
        "期待下一集" to "Can't wait for the next episode!",
        "支持" to "Great series, keep it up!",
        "打卡" to "Watching live!",
        "好看" to "Loving this!",
        "太爽了" to "So satisfying!",
        "强烈推荐" to "Highly recommended!",
        "一口气看完" to "Binged the whole series in one go!",
        "剧情反转太绝了" to "The plot twist was incredible!"
    )

    private val CJK_REGEX = Regex("[\\u4E00-\\u9FFF]")

    fun formatDramaTitle(rawTitle: String?): String {
        if (rawTitle.isNullOrBlank()) return ""
        val title = stripEmojis(rawTitle).trim()
        if (title.isEmpty()) return ""
        KNOWN_DRAMAS[title]?.let { return it }

        var translated = title
        if (CJK_REGEX.containsMatchIn(translated)) {
            for ((pattern, replacement) in KEYWORD_MAP) {
                translated = pattern.replace(translated, replacement)
            }
            if (CJK_REGEX.containsMatchIn(translated)) {
                translated = CJK_REGEX.replace(translated) { matchResult ->
                    val ch = matchResult.value.firstOrNull()
                    val mapped = if (ch != null) CHAR_MAP[ch] else null
                    if (mapped != null) " $mapped " else " "
                }
            }
        }
        val cleaned = cleanPunctuation(translated)
        return cleaned.ifEmpty { "Short Drama" }
    }

    fun formatDramaTag(rawTag: String?): String {
        if (rawTag.isNullOrBlank()) return ""
        val tag = stripEmojis(rawTag).trim()
        if (tag.isEmpty()) return ""
        KNOWN_TAGS[tag]?.let { return it }
        if (!CJK_REGEX.containsMatchIn(tag)) return cleanPunctuation(tag)
        var translated = tag
        for ((pattern, replacement) in KEYWORD_MAP) {
            translated = pattern.replace(translated, replacement)
        }
        translated = CJK_REGEX.replace(translated) { m ->
            val ch = m.value.firstOrNull()
            val mapped = if (ch != null) CHAR_MAP[ch] else null
            if (mapped != null) " $mapped " else " "
        }
        val cleaned = cleanPunctuation(translated)
        return cleaned.ifBlank { "Drama" }
    }

    fun formatDramaAuthor(rawAuthor: String?): String {
        if (rawAuthor.isNullOrBlank()) return ""
        val author = stripEmojis(rawAuthor).removePrefix("@").trim()
        if (author.isEmpty()) return ""
        KNOWN_AUTHORS[author]?.let { return it }
        if (!CJK_REGEX.containsMatchIn(author)) return cleanPunctuation(author)
        return formatDramaTitle(author).replace(" ", "")
    }

    fun formatDramaDesc(rawDesc: String?): String {
        if (rawDesc.isNullOrBlank()) return ""
        val desc = stripEmojis(rawDesc).trim()
        if (desc.isEmpty()) return ""
        if (!CJK_REGEX.containsMatchIn(desc)) return cleanPunctuation(desc)
        KNOWN_DRAMAS[desc]?.let { return it }
        var translated = desc
        for ((pattern, replacement) in KEYWORD_MAP) {
            translated = pattern.replace(translated, replacement)
        }
        // Only keep meaningful keyword matches instead of emitting broken char-by-char gibberish
        val remainingCjk = CJK_REGEX.findAll(translated).count()
        val totalCjk = CJK_REGEX.findAll(desc).count().coerceAtLeast(1)
        if (remainingCjk.toFloat() / totalCjk.toFloat() > 0.45f) {
            return ""
        }
        translated = CJK_REGEX.replace(translated, " ")
        return cleanPunctuation(translated)
    }

    fun formatCommentText(rawText: String?): String {
        if (rawText.isNullOrBlank()) return ""
        val text = stripEmojis(rawText).trim()
        if (text.isEmpty()) return ""
        COMMON_COMMENTS[text]?.let { return it }
        if (!CJK_REGEX.containsMatchIn(text)) return cleanPunctuation(text)
        return formatDramaDesc(text)
    }

    fun localizeError(raw: Throwable?): String {
        val msg = raw?.message?.trim().orEmpty()
        if (msg.isEmpty()) return "An unexpected error occurred."
        if (msg.contains("视频不存在") || msg.contains("不可播放")) {
            return "This video is currently unavailable or has expired."
        }
        if (msg.contains("请先登录")) {
            return "Please sign in to access this feature."
        }
        if (msg.contains("timeout", ignoreCase = true) || msg.contains("超时")) {
            return "Network timeout. Please check your internet connection."
        }
        if (CJK_REGEX.containsMatchIn(msg)) {
            return "This content is temporarily unavailable."
        }
        return msg
    }

    fun translateTitle(rawTitle: String?, id: Int = 0): String = formatDramaTitle(rawTitle)
    fun translateTag(rawTag: String?): String = formatDramaTag(rawTag)
    fun containsCjk(text: String): Boolean = CJK_REGEX.containsMatchIn(text)

    fun reverseSearchKeywords(englishQuery: String): List<String> {
        val q = englishQuery.trim().lowercase()
        if (q.length < 2 || containsCjk(q)) return emptyList()
        val matches = linkedSetOf<String>()
        KNOWN_DRAMAS.forEach { (cn, en) ->
            if (en.lowercase().contains(q) || q.contains(en.lowercase())) {
                matches.add(cn)
            }
        }
        KNOWN_TAGS.forEach { (cn, en) ->
            val enLower = en.lowercase()
            if (enLower == q || enLower.contains(q) || q.contains(enLower)) {
                matches.add(cn)
            }
        }
        val words = q.split(Regex("\\s+")).filter { it.length >= 3 }
        for (word in words) {
            KNOWN_TAGS.forEach { (cn, en) ->
                if (en.lowercase().contains(word)) {
                    matches.add(cn)
                }
            }
        }
        return matches.take(3)
    }

    fun stripEmojis(text: String): String {
        return text
            .replace(Regex("[\\uD83C-\\uDBFF\\uDC00-\\uDFFF]+"), "")
            .replace(Regex("[\\u2600-\\u27BF]+"), "")
            .trim()
    }

    private fun cleanPunctuation(text: String): String {
        return text
            .replace(Regex("[《》【】\\[\\]]"), "")
            .replace(Regex("[“”]"), "\"")
            .replace(Regex("[‘’]"), "'")
            .replace(Regex("\\s*[、，,]+\\s*"), ", ")
            .replace(Regex("\\s*[。]+\\s*"), ". ")
            .replace(Regex("\\s*[:：]+\\s*"), ": ")
            .replace(Regex("\\s+"), " ")
            .trim(' ', ':', '.', ',', ';', '-', '#', '(', ')', '（', '）')
    }
}
