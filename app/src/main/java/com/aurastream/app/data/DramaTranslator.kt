package com.aurastream.app.data

import android.content.Context
import android.os.Build
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.flow.StateFlow
import java.util.Locale
import java.util.concurrent.ConcurrentHashMap

/**
 * AuraStream Intelligent Drama Title, Genre & Dialogue Translator.
 * Combines:
 * - Tier 0: Persistent local disk + memory cache (instant O(1) hits)
 * - Tier 1: Curated drama/tag/studio glossary
 * - Tier 2: Expanded phrase/character + Android ICU Pinyin transliteration fallback
 *   so distinct dramas never collapse into duplicate "Short Drama" placeholders.
 *
 * Guarantees zero untranslated Chinese characters in English mode and zero emojis.
 * Created by AAA.
 */
object DramaTranslator {

    val translationVersion: StateFlow<Long> get() = HybridDramaTranslator.translationVersion
    val translationUpdates: SharedFlow<TranslationBatchDelta> get() = HybridDramaTranslator.translationUpdates

    fun init(context: Context) {
        HybridDramaTranslator.init(context)
    }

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
        "欢喜" to "Blissful Romance",
        "运动员湿身互攻" to "Rival Athletes: Wet Encounter",
        "姐在囧途泰国篇" to "Sister Lost in Thailand",
        "姐在囧途" to "Sister on a Wild Journey",
        "妇科圣手" to "The Gynecology Master",
        "榨干我吧！植物娘" to "Drain Me! Botanical Girl",
        "榨干我吧!植物娘" to "Drain Me! Botanical Girl",
        "植物娘" to "Botanical Girl",
        "无奸道" to "Path of Deception",
        "潘金莲" to "Golden Lotus Chronicles",
        "回复术士的重启人生" to "Redo of Healer",
        "回复术士的重启人生无删减" to "Redo of Healer",
        "回复术士" to "Redo of Healer",
        "黄瓜短剧" to "Emerald Short Drama",
        "冬情" to "Winter Passion",
        "妈妈陪儿高考" to "Mom Accompanies Son to College Exam",
        "妈妈陪儿子高考" to "Mom Accompanies Son to College Exam",
        "陪儿高考" to "Accompanying Son to College Exam",
        "陪儿子高考" to "Accompanying Son to College Exam",
        "艳风流" to "Passionate Romance",
        "恨风流" to "Bitter Romance",
        "风流" to "Passionate Romance",
        "宁负苍天不负卿" to "Defying Heaven for You",
        "催眠" to "Hypnosis",
        "催眠系统" to "Hypnosis System",
        "时停" to "Time-Stop",
        "催眠时停" to "Hypnosis & Time-Stop",
        "母子" to "Mother and Son",
        "姐正在落水" to "Sister Falling Into the Water",
        "红果短剧原创爆款专辑" to "RedBerry Original Trending Hits Collection",
        "黄果短剧原创爆款专辑" to "Golden Shorts Original Trending Hits Collection",
        "皇果短剧原创爆款专辑" to "Imperial Shorts Original Trending Hits Collection",
        "精品高分AI短剧专辑" to "Top-Rated AI Short Drama Collection",
        "家庭伦理AI短剧专辑" to "Family Drama AI Short Drama Collection",
        "灵异诡事AI短剧专辑" to "Supernatural Tales AI Short Drama Collection",
        "灵异鬼事AI短剧专辑" to "Supernatural Tales AI Short Drama Collection"
    )

    private val KEYWORD_MAP: List<Pair<Regex, String>> = listOf(
        Regex("姐在囧途泰国篇") to "Sister Lost in Thailand ",
        Regex("姐在囧途") to "Sister on a Wild Journey ",
        Regex("妇科圣手") to "The Gynecology Master ",
        Regex("榨干我吧[！!]?植物娘") to "Drain Me! Botanical Girl ",
        Regex("无奸道") to "Path of Deception ",
        Regex("潘金莲") to "Golden Lotus Chronicles ",
        Regex("黄瓜短剧") to "Emerald Short Drama ",
        Regex("冬情") to "Winter Passion ",
        Regex("妈妈") to "Mom ",
        Regex("母亲") to "Mother ",
        Regex("陪儿子|陪儿") to "Accompanies Son ",
        Regex("高考") to "College Exam ",
        Regex("宁负苍天不负卿") to "Defying Heaven for You ",
        Regex("苍天") to "Heaven ",
        Regex("风流") to "Romance ",
        Regex("艳情|春宵") to "Passionate Night ",
        Regex("催眠") to "Hypnosis ",
        Regex("时停") to "Time-Stop ",
        Regex("母子") to "Mother & Son ",
        Regex("父子") to "Father & Son ",
        Regex("夫妻") to "Couple ",
        Regex("植物娘") to "Botanical Girl ",
        Regex("植物") to "Botanical ",
        Regex("榨干") to "Drain ",
        Regex("妇科") to "Gynecology ",
        Regex("圣手") to "Master Healer ",
        Regex("囧途") to "Lost Journey ",
        Regex("泰国篇") to "Thailand Chapter ",
        Regex("泰国") to "Thailand ",
        Regex("无间道|无奸道") to "Path of Deception ",
        Regex("黄瓜") to "Emerald ",
        Regex("红果短剧|红果") to "RedBerry ",
        Regex("皇果短剧|皇果") to "Imperial Shorts ",
        Regex("黄果短剧|黄果") to "Golden Shorts ",
        Regex("原创爆款") to "Original Hits ",
        Regex("爆款") to "Trending Hits ",
        Regex("原创") to "Original ",
        Regex("精选") to "Curated ",
        Regex("热门") to "Trending ",
        Regex("精品高分") to "Top-Rated ",
        Regex("精品") to "Curated ",
        Regex("高分") to "Top-Rated ",
        Regex("家庭伦理") to "Family Drama ",
        Regex("伦理") to "Family Drama ",
        Regex("灵异诡事|奇闻异事") to "Supernatural Tales ",
        Regex("灵异鬼事") to "Supernatural Stories ",
        Regex("灵异") to "Supernatural ",
        Regex("诡事") to "Supernatural Tales ",
        Regex("鬼事|鬼故事") to "Ghost Stories ",
        Regex("古风") to "Ancient Style ",
        Regex("落水") to "Falling Into Water ",
        Regex("正在") to " ",
        Regex("专辑|合集") to "Collection ",
        Regex("AI短剧|ai短剧") to "AI Short Drama ",
        Regex("直播带货王") to "Livestream Sales King ",
        Regex("直播") to "Livestream ",
        Regex("存在感") to "Presence ",
        Regex("东京牛头人") to "Tokyo Rival ",
        Regex("战国") to "Warring States ",
        Regex("任意门") to "Dimension Door ",
        Regex("欲望支付") to "Desire Payment ",
        Regex("蜜桃") to "Peach ",
        Regex("离异") to "Divorced ",
        Regex("姨妈") to "Aunt ",
        Regex("同学的") to "Classmate's ",
        Regex("同学") to "Classmate ",
        Regex("精神小妹") to "Rebel Girl ",
        Regex("借钱给") to "Lending Money to ",
        Regex("短剧") to "Short Drama ",
        Regex("家庭") to "Family ",
        Regex("第一季") to "Season 1 ",
        Regex("第二季") to "Season 2 ",
        Regex("第三季") to "Season 3 ",
        Regex("大结局") to "Grand Finale ",
        Regex("番外篇|番外") to "Special Chapter ",
        Regex("女友") to "Girlfriend ",
        Regex("男友") to "Boyfriend ",
        Regex("寡妇") to "Widow ",
        Regex("杂货店") to "Grocery Store ",
        Regex("女大学生") to "Female College Student ",
        Regex("大学生") to "College Student ",
        Regex("女英雄") to "Heroine ",
        Regex("私奔") to "Elopement ",
        Regex("父女") to "Father & Daughter ",
        Regex("兄妹") to "Brother & Sister ",
        Regex("姐弟") to "Sister & Brother ",
        Regex("师生") to "Teacher & Student ",
        Regex("短篇|小篇") to "Short Story ",
        Regex("艳福风流传?") to "Charming Fortune: Romance Legend ",
        Regex("有五个姐姐的我") to "My Five Elder Sisters ",
        Regex("五个姐姐") to "Five Elder Sisters ",
        Regex("运动员") to "Athlete ",
        Regex("湿身") to "Wet ",
        Regex("互攻") to "Rivals ",
        Regex("霸道总裁|霸总") to "Domineering CEO ",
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
        Regex("深爱|深情") to "Deep Love ",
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
        Regex("契约") to "Contract ",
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
        Regex("真相") to "Truth ",
        Regex("背叛") to "Betrayal ",
        Regex("救赎") to "Redemption ",
        Regex("守护") to "Guardian ",
        Regex("倾城") to "Breathtaking ",
        Regex("绝色") to "Peerless Beauty ",
        Regex("红颜") to "Beauty ",
        Regex("校花") to "Campus Belle ",
        Regex("校草") to "Campus Prince ",
        Regex("女神") to "Goddess ",
        Regex("男神") to "Heartthrob ",
        Regex("秘书") to "Secretary ",
        Regex("邻居") to "Neighbor ",
        Regex("房东") to "Landlord ",
        Regex("医生") to "Doctor ",
        Regex("护士") to "Nurse ",
        Regex("老师") to "Teacher ",
        Regex("教练") to "Coach ",
        Regex("室友") to "Roommate ",
        Regex("同桌") to "Classmate ",
        Regex("公主") to "Princess ",
        Regex("皇后") to "Empress ",
        Regex("皇子|王子") to "Prince ",
        Regex("将军") to "General ",
        Regex("影帝") to "Film Star ",
        Regex("明星") to "Superstar ",
        Regex("师尊") to "Grandmaster ",
        Regex("魔尊") to "Demon Lord ",
        Regex("反派") to "Villain ",
        Regex("攻略") to "Conquest ",
        Regex("穿越") to "Time Travel ",
        Regex("黑化") to "Dark Turn ",
        Regex("夜色") to "Nightfall ",
        Regex("传奇") to "Legend ",
        Regex("物语") to "Chronicles ",
        Regex("日记") to "Diary ",
        Regex("游戏") to "Game ",
        Regex("陷阱") to "Trap ",
        Regex("觉醒") to "Awakening ",
        Regex("崛起") to "Rising ",
        Regex("巅峰") to "Pinnacle ",
        Regex("校园") to "Campus ",
        Regex("宿舍") to "Dormitory ",
        Regex("足球") to "Football ",
        Regex("篮球") to "Basketball ",
        Regex("游泳") to "Swimming ",
        Regex("健身") to "Fitness ",
        Regex("爱情") to "Love ",
        Regex("故事") to "Story ",
        Regex("秘密花园") to "Secret Garden ",
        Regex("暗恋") to "Secret Crush ",
        Regex("初恋") to "First Love ",
        Regex("热恋") to "Passionate Love ",
        Regex("离婚后") to "After Divorce: ",
        Regex("离婚") to "Divorce ",
        Regex("结婚") to "Marriage ",
        Regex("怀孕") to "Secret Pregnancy ",
        Regex("闺蜜") to "Best Friend ",
        Regex("婆婆") to "Mother-in-Law ",
        Regex("岳母") to "Mother-in-Law ",
        Regex("保镖") to "Bodyguard ",
        Regex("保安") to "Undercover Guard ",
        Regex("女帝") to "Empress ",
        Regex("皇上") to "Emperor ",
        Regex("太子") to "Crown Prince ",
        Regex("王爷") to "Royal Prince ",
        Regex("神算") to "Grand Oracle ",
        Regex("鉴宝") to "Treasure Appraiser ",
        Regex("赌石") to "Jade Gamble ",
        Regex("外卖") to "Delivery Hero ",
        Regex("重生之") to "Rebirth: "
    )

    private val CHAR_MAP = mapOf(
        '天' to "Heaven", '地' to "Earth", '人' to "Mortal", '神' to "Divine", '仙' to "Immortal",
        '龙' to "Dragon", '凤' to "Phoenix", '虎' to "Tiger", '狼' to "Wolf", '医' to "Doctor",
        '圣' to "Saint", '尊' to "Lord", '王' to "King", '帝' to "Emperor", '皇' to "Ruler",
        '霸' to "Overlord", '狂' to "Wild", '战' to "Battle", '武' to "Martial", '剑' to "Sword",
        '刀' to "Blade", '宗' to "Sect", '门' to "Clan", '阁' to "Pavilion", '殿' to "Palace",
        '家' to "Family", '花' to "Flower", '月' to "Moon", '星' to "Star", '云' to "Cloud",
        '雨' to "Rain", '雪' to "Snow", '冰' to "Ice", '火' to "Fire", '雷' to "Thunder",
        '金' to "Golden", '银' to "Silver", '玉' to "Jade", '宝' to "Treasure", '情' to "Passion",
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
        '紫' to "Violet", '青' to "Azure", '白' to "White", '黑' to "Dark", '黄' to "Golden",
        '绿' to "Emerald", '蓝' to "Sapphire",
        '一' to "One", '二' to "Two", '三' to "Three", '四' to "Four", '五' to "Five",
        '六' to "Six", '七' to "Seven", '八' to "Eight", '九' to "Nine", '十' to "Ten",
        '百' to "Hundred", '千' to "Thousand", '万' to "Ten Thousand", '亿' to "Billion",
        '第' to "Ep", '集' to "Episode", '季' to "Season", '录' to "Chronicles", '传' to "Legend",
        '亲' to "Kin", '骨' to "Bone", '肉' to "Flesh", '血' to "Blood", '泪' to "Tears",
        '心' to "Heart", '魂' to "Soul", '春' to "Spring", '夏' to "Summer", '秋' to "Autumn", '冬' to "Winter",
        '风' to "Wind", '流' to "Flow", '欢' to "Joy", '喜' to "Bliss", '欲' to "Desire",
        '域' to "Realm", '猎' to "Hunter", '手' to "Master", '秘' to "Secret", '密' to "Hidden",
        '禁' to "Forbidden", '忌' to "Taboo", '深' to "Deep", '宫' to "Palace", '后' to "Empress",
        '妃' to "Consort", '主' to "Master", '将' to "General", '军' to "Army", '侠' to "Hero",
        '妖' to "Spirit", '狐' to "Fox", '魅' to "Charm", '惑' to "Tempt", '迷' to "Lost",
        '失' to "Fallen", '错' to "Wrong", '乱' to "Chaos", '罪' to "Sin", '真' to "True",
        '假' to "Fake", '谎' to "Lie", '言' to "Words", '誓' to "Vow", '约' to "Pact",
        '缘' to "Fate", '宿' to "Destiny", '时' to "Time", '岁' to "Years", '记' to "Tale",
        '忆' to "Memory", '奇' to "Wonder", '遇' to "Encounter", '境' to "Horizon", '无' to "Boundless",
        '双' to "Twin", '娇' to "Graceful", '柔' to "Gentle", '冷' to "Cold", '暖' to "Warm",
        '傲' to "Proud", '孤' to "Lone", '独' to "Sole", '寂' to "Silent",
        '母' to "Mother", '父' to "Father", '兄' to "Brother", '弟' to "Brother", '姐' to "Sister",
        '妹' to "Sister", '姑' to "Maiden", '娘' to "Girl", '嫂' to "Sister-in-Law", '姨' to "Aunt",
        '师' to "Master", '徒' to "Disciple", '友' to "Friend", '敌' to "Rival", '客' to "Guest",
        '城' to "City", '国' to "Kingdom", '村' to "Village", '岛' to "Island", '楼' to "Tower",
        '院' to "Courtyard", '屋' to "House", '路' to "Road", '途' to "Journey",
        '胜' to "Victory", '败' to "Fall", '破' to "Break", '灭' to "Ruin",
        '死' to "Death", '醒' to "Awaken", '醉' to "Intoxicated", '笑' to "Smile",
        '哭' to "Weep", '追' to "Chase", '逃' to "Escape", '守' to "Guard", '护' to "Protect",
        '抢' to "Seize", '夺' to "Claim", '换' to "Swap", '藏' to "Hidden", '现' to "Revealed",
        '身' to "Body", '湿' to "Wet", '攻' to "Strike", '互' to "Mutual", '运' to "Fate",
        '动' to "Pulse", '员' to "Player", '热' to "Heat", '烈' to "Fierce", '甜' to "Sweet",
        '苦' to "Bitter", '痛' to "Pain", '吻' to "Kiss", '拥' to "Embrace", '抱' to "Hold",
        '剧' to "Drama", '场' to "Theater", '社' to "Studio", '馆' to "Hall", '室' to "Room",
        '妇' to "Lady", '科' to "Clinic", '植' to "Botanical", '物' to "Spirit", '道' to "Path",
        '奸' to "Deception", '囧' to "Lost", '泰' to "Thai", '篇' to "Chapter", '短' to "Short",
        '莲' to "Lotus", '瓜' to "Melon", '榨' to "Drain", '干' to "Dry",
        '艳' to "Passionate", '妈' to "Mom", '陪' to "Accompany", '考' to "Exam",
        '宁' to "Rather", '负' to "Betray", '苍' to "Azure", '卿' to "Beloved",
        '停' to "Stop", '儿' to "Son", '闺' to "Boudoir",
        '落' to "Falling", '水' to "Water", '正' to "Just", '诡' to "Uncanny", '事' to "Tales",
        '精' to "Fine", '品' to "Work", '伦' to "Ethics", '理' to "Reason",
        '原' to "Original", '创' to "Creation", '爆' to "Hit", '款' to "Edition",
        '专' to "Special", '辑' to "Collection", '果' to "Berry", '古' to "Ancient",
        '选' to "Select", '热' to "Hot"
    )

    private val STOPWORD_CHARS = setOf('在', '的', '了', '吧', '呢', '啊', '呀', '吗', '之', '与', '和', '是', '我', '你', '他', '她')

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
        "大女主" to "Female Lead",
        "大男主" to "Male Lead",
        "男主" to "Male Lead",
        "女主" to "Female Lead",
        "双强" to "Power Couple",
        "马甲" to "Secret Identity",
        "系统" to "System",
        "校园" to "Campus",
        "权谋" to "Palace Intrigue",
        "历史" to "Historical",
        "奇幻" to "Mythic Fantasy",
        "惊悚" to "Thriller",
        "恐怖" to "Horror",
        "冒险" to "Adventure",
        "丧尸" to "Zombie",
        "娱乐圈" to "Entertainment",
        "解放" to "Liberation",
        "医馆" to "Medical",
        "霸总" to "CEO",
        "伦理" to "Family Drama",
        "鬼事" to "Ghost Stories",
        "直播露点" to "Live Stream",
        "露点" to "Highlight",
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
        "后宫" to "Royal Court",
        "纯爱" to "Pure Romance",
        "双男主" to "Dual Male Leads",
        "双女主" to "Dual Female Leads",
        "暗黑" to "Dark Thriller",
        "脑洞" to "Sci-Fi Twist",
        "性转" to "Gender Swap",
        "百合" to "Girls' Love",
        "女同" to "Girls' Love",
        "耽美" to "Boys' Love",
        "男同" to "Boys' Love",
        "女强" to "Strong Heroine",
        "男频" to "Action",
        "女频" to "Romance",
        "虐渣" to "Revenge",
        "校园恋爱" to "Campus Romance",
        "都市异能" to "Urban Superpowers",
        "现代言情" to "Modern Romance",
        "古代言情" to "Historical Romance",
        "乡村" to "Village",
        "海岛" to "Island",
        "古风" to "Ancient Style",
        "国风" to "Traditional Style",
        "诡事" to "Supernatural Tales",
        "异事" to "Supernatural Tales",
        "精选" to "Curated",
        "热门" to "Trending",
        "私奔" to "Elopement",
        "父女" to "Father & Daughter",
        "兄妹" to "Brother & Sister",
        "姐弟" to "Sister & Brother",
        "师生" to "Teacher & Student",
        "乱伦" to "Taboo Family",
        "年下" to "Younger Partner",
        "年上" to "Older Partner",
        "短篇" to "Short Story",
        "小篇" to "Short Story",
        "犯罪" to "Crime",
        "罪案" to "Crime",
        "日系" to "Japanese Style",
        "日剧" to "J-Drama",
        "韩剧" to "K-Drama",
        "女友" to "Girlfriend",
        "寡妇" to "Widow"
    )

    internal val TAG_DISPLAY_ALIASES = mapOf(
        "yu le quan" to "Entertainment",
        "sang shi" to "Zombie",
        "du shi" to "Urban",
        "xian xia" to "Fantasy",
        "xuan huan" to "Mythic",
        "yan qing" to "Romance",
        "gu zhuang" to "Costume",
        "re xue" to "Action",
        "hou gong" to "Harem",
        "chuan yue" to "Time Travel",
        "xi tong" to "System",
        "zhong sheng" to "Rebirth",
        "ni xi" to "Comeback",
        "gao xiao" to "Comedy",
        "kong bu" to "Horror",
        "xuan yi" to "Mystery",
        "ke huan" to "Sci-Fi",
        "xiao yuan" to "Campus",
        "mao xian" to "Adventure",
        "jie fang" to "Liberation",
        "zhi bo lu dian" to "Live Stream",
        "lu dian" to "Highlight",
        "si ben" to "Elopement",
        "nian xia" to "Younger Partner",
        "nian shang" to "Older Partner",
        "father lady" to "Father & Daughter",
        "brother sister" to "Brother & Sister",
        "sister brother" to "Sister & Brother",
        "master life" to "Teacher & Student",
        "chaos ethics" to "Taboo Family",
        "little chapter" to "Short Story",
        "doctor courtyard" to "Medical",
        "great lord master" to "Male Lead",
        "strong female lead" to "Female Lead",
        "ntr" to "NTR",
        "bl" to "Boys' Love",
        "gl" to "Girls' Love",
        "nantong" to "Boys' Love",
        "nvtong" to "Girls' Love",
        "ai" to "AI"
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
        "红果剧场" to "RedBerryShorts",
        "黄瓜短剧" to "EmeraldShorts"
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
        "剧情反转太绝了" to "The plot twist was incredible!",
        "这剧情在好几个地方看过" to "I've seen this plot in several places",
        "这剧情在好几个地方看过了" to "I've seen this plot in several places already",
        "演技在线" to "The acting is really solid",
        "终于等到更新了" to "Finally waited for the new update",
        "不够看啊" to "Not enough episodes to watch",
        "女主智商在线" to "The female lead is actually smart",
        "男主太宠了" to "The male lead spoils her so much",
        "笑死我了" to "This made me laugh so hard",
        "太甜了吧" to "This is way too sweet",
        "前面虐后面甜" to "Heartbreaking at first, sweet later",
        "沙发" to "First comment!"
    )

    private val COMMENT_PHRASE_MAP: List<Pair<Regex, String>> = listOf(
        Regex("这剧情在好几个地方看过了?") to "I've seen this plot in several places ",
        Regex("好几个地方") to "several places ",
        Regex("好几个") to "several ",
        Regex("地方") to "places ",
        Regex("看过") to "have seen ",
        Regex("剧情") to "plot ",
        Regex("演技") to "acting ",
        Regex("在线") to "on point ",
        Regex("男主") to "the male lead ",
        Regex("女主") to "the female lead ",
        Regex("配角") to "supporting cast ",
        Regex("反派") to "the villain ",
        Regex("更新") to "update ",
        Regex("快点") to "faster ",
        Regex("下一集") to "next episode ",
        Regex("结局") to "ending ",
        Regex("反转") to "plot twist ",
        Regex("好看") to "great to watch ",
        Regex("好帅") to "so handsome ",
        Regex("好美|漂亮") to "so gorgeous ",
        Regex("喜欢") to "love ",
        Regex("推荐") to "recommend ",
        Regex("支持") to "support ",
        Regex("期待") to "looking forward to ",
        Regex("一口气") to "in one sitting ",
        Regex("看完") to "finished watching ",
        Regex("不够看") to "not enough episodes ",
        Regex("终于") to "finally ",
        Regex("太甜了?") to "so sweet ",
        Regex("太虐了?") to "so heartbreaking ",
        Regex("太爽了?") to "so satisfying ",
        Regex("太绝了?") to "so awesome ",
        Regex("笑死") to "hilarious ",
        Regex("感动") to "touching ",
        Regex("心疼") to "feel sorry for ",
        Regex("无语") to "speechless ",
        Regex("厉害") to "impressive ",
        Regex("神作") to "masterpiece ",
        Regex("不错") to "pretty good ",
        Regex("加油") to "keep it up ",
        Regex("打卡") to "checking in ",
        Regex("第一") to "first ",
        Regex("求") to "please share ",
        Regex("名字|剧名") to "drama title ",
        Regex("背景音乐|BGM") to "background music ",
        Regex("这个|这") to "this ",
        Regex("那个|那") to "that ",
        Regex("什么") to "what ",
        Regex("怎么") to "how ",
        Regex("为什么") to "why ",
        Regex("真的") to "really ",
        Regex("非常|特别") to "very "
    )

    private val CJK_REGEX = Regex("[\\u3040-\\u30FF\\u3400-\\u4DBF\\u4E00-\\u9FFF\\uAC00-\\uD7AF\\uF900-\\uFAFF]")
    private const val MAX_FALLBACK_MEMO_ENTRIES = 1000
    private val fallbackTitleMemo = ConcurrentHashMap<String, String>()
    private val fallbackTagMemo = ConcurrentHashMap<String, String>()
    private val fallbackAuthorMemo = ConcurrentHashMap<String, String>()
    private val fallbackDescMemo = ConcurrentHashMap<String, String>()
    private val fallbackCommentMemo = ConcurrentHashMap<String, String>()

    private fun memoPut(cache: ConcurrentHashMap<String, String>, key: String, value: String) {
        if (cache.size >= MAX_FALLBACK_MEMO_ENTRIES) {
            cache.clear()
        }
        cache[key] = value
    }

    fun trimMemoryCache(maxEntriesPerMap: Int = 0) {
        val caches = arrayOf(
            fallbackTitleMemo,
            fallbackTagMemo,
            fallbackAuthorMemo,
            fallbackDescMemo,
            fallbackCommentMemo
        )
        if (maxEntriesPerMap <= 0) {
            caches.forEach { it.clear() }
            return
        }
        caches.forEach { cache ->
            if (cache.size > maxEntriesPerMap) {
                val iter = cache.keys.iterator()
                while (iter.hasNext() && cache.size > maxEntriesPerMap) {
                    iter.next()
                    iter.remove()
                }
            }
        }
    }

    fun normalizeRawTitleKey(rawTitle: String?): String {
        if (rawTitle.isNullOrBlank()) return ""
        val clean = stripHtmlToCleanText(stripEmojis(rawTitle)).trim()
        return if (clean.isNotEmpty() && CJK_REGEX.containsMatchIn(clean)) clean else ""
    }

    fun normalizeRawDescKey(rawDesc: String?, maxLen: Int = 1600): String {
        if (rawDesc.isNullOrBlank()) return ""
        val plain = stripHtmlToCleanText(stripEmojis(rawDesc)).trim()
        if (plain.isEmpty() || !CJK_REGEX.containsMatchIn(plain)) return ""
        return if (plain.length <= maxLen) plain else plain.take(maxLen).trim()
    }

    fun formatDramaTitle(rawTitle: String?): String {
        if (rawTitle.isNullOrBlank()) return ""
        val title = stripHtmlToCleanText(stripEmojis(rawTitle)).trim()
        if (title.isEmpty()) return ""
        if (!CJK_REGEX.containsMatchIn(title)) return cleanPunctuation(title)

        // Tier 1: Curated glossary always takes precedence over stale disk cache entries
        KNOWN_DRAMAS[title]?.let { return it }
        // Tier 0: Cached online/local translation
        HybridDramaTranslator.getCached(TranslationFieldKind.TITLE, title)?.let { cached ->
            if (!isGenericPlaceholderTitle(cached, title)) return cached
        }

        fallbackTitleMemo[title]?.let { memo ->
            HybridDramaTranslator.enqueue(TranslationFieldKind.TITLE, title, memo)
            return memo
        }
        // Tier 4: Instant semantic English fallback (prioritizing meaning over Pinyin) while queueing async online translation
        val fallback = buildInstantTitleFallback(title)
        memoPut(fallbackTitleMemo, title, fallback)
        HybridDramaTranslator.enqueue(TranslationFieldKind.TITLE, title, fallback)
        return fallback
    }

    fun formatDramaTag(rawTag: String?): String {
        if (rawTag.isNullOrBlank()) return ""
        val tag = stripEmojis(rawTag).trim()
        if (tag.isEmpty()) return ""
        if (!CJK_REGEX.containsMatchIn(tag)) {
            val cleaned = cleanPunctuation(tag)
            return TAG_DISPLAY_ALIASES[cleaned.lowercase(Locale.ROOT)] ?: cleaned
        }

        KNOWN_TAGS[tag]?.let { return it }
        HybridDramaTranslator.getCached(TranslationFieldKind.TAG, tag)?.let { cached ->
            return TAG_DISPLAY_ALIASES[cached.trim().lowercase(Locale.ROOT)] ?: cached
        }

        fallbackTagMemo[tag]?.let { cached ->
            val resolved = TAG_DISPLAY_ALIASES[cached.trim().lowercase(Locale.ROOT)] ?: cached
            HybridDramaTranslator.enqueue(TranslationFieldKind.TAG, tag, resolved)
            return resolved
        }
        val fallback = buildInstantTagFallback(tag).let { raw ->
            TAG_DISPLAY_ALIASES[raw.trim().lowercase(Locale.ROOT)] ?: raw
        }
        memoPut(fallbackTagMemo, tag, fallback)
        HybridDramaTranslator.enqueue(TranslationFieldKind.TAG, tag, fallback)
        return fallback
    }

    fun formatDramaAuthor(rawAuthor: String?): String {
        if (rawAuthor.isNullOrBlank()) return ""
        val author = stripEmojis(rawAuthor).removePrefix("@").trim()
        if (author.isEmpty()) return ""
        if (!CJK_REGEX.containsMatchIn(author)) {
            return AuraSecurityGuard.sanitizeAuthorDisplayName(cleanPunctuation(author))
        }

        HybridDramaTranslator.getCached(TranslationFieldKind.AUTHOR, author)?.let {
            return AuraSecurityGuard.sanitizeAuthorDisplayName(it)
        }
        KNOWN_AUTHORS[author]?.let {
            return AuraSecurityGuard.sanitizeAuthorDisplayName(it)
        }

        fallbackAuthorMemo[author]?.let { memo ->
            HybridDramaTranslator.enqueue(TranslationFieldKind.AUTHOR, author, memo)
            return AuraSecurityGuard.sanitizeAuthorDisplayName(memo)
        }
        val base = buildInstantAuthorFallback(author)
        memoPut(fallbackAuthorMemo, author, base)
        HybridDramaTranslator.enqueue(TranslationFieldKind.AUTHOR, author, base)
        return AuraSecurityGuard.sanitizeAuthorDisplayName(base)
    }

    const val UNTRANSLATED_ARTICLE_NOTICE =
        "Original article text is in Chinese. An offline English translation is not yet available."

    private val COMMON_ENGLISH_STOPWORDS = setOf(
        "the", "and", "to", "of", "in", "is", "it", "for", "with", "on", "at", "by",
        "from", "this", "that", "was", "are", "be", "as", "you", "she", "he", "his",
        "her", "they", "will", "have", "has", "had", "not", "but", "or", "an", "can", "all"
    )

    fun looksLikeUntranslatedPinyinWall(text: String): Boolean {
        val tokens = text.trim()
            .split(WHITESPACE_REGEX)
            .map { it.trim { ch -> !ch.isLetter() } }
            .filter { it.length >= 2 }
        if (tokens.size < 14) return false
        var titleCased = 0
        var stopwords = 0
        for (token in tokens) {
            if (token[0].isUpperCase() && token.drop(1).all { it.isLowerCase() }) {
                titleCased++
            }
            if (token.lowercase(Locale.ROOT) in COMMON_ENGLISH_STOPWORDS) {
                stopwords++
            }
        }
        val titleRatio = titleCased.toFloat() / tokens.size.toFloat()
        val stopRatio = stopwords.toFloat() / tokens.size.toFloat()
        return titleRatio >= 0.85f && stopRatio <= 0.08f
    }

    private val PINYIN_COLLIDING_STOPWORDS = setOf("he", "an", "in", "by", "as", "or", "to", "it", "is", "at", "on", "be")

    private fun looksLikeShortPinyinLine(text: String): Boolean {
        val tokens = text.trim()
            .split(WHITESPACE_REGEX)
            .map { it.trim { ch -> !ch.isLetter() } }
            .filter { it.length >= 2 }
        if (tokens.size < 4) return false
        var titleCased = 0
        var stopwords = 0
        for (token in tokens) {
            if (token.all { it.isUpperCase() } || (token[0].isUpperCase() && token.drop(1).all { it.isLowerCase() })) {
                titleCased++
            }
            val lower = token.lowercase(Locale.ROOT)
            if (lower in COMMON_ENGLISH_STOPWORDS && !(token[0].isUpperCase() && lower in PINYIN_COLLIDING_STOPWORDS)) {
                stopwords++
            }
        }
        val titleRatio = titleCased.toFloat() / tokens.size.toFloat()
        val stopRatio = stopwords.toFloat() / tokens.size.toFloat()
        return titleRatio >= 0.85f && stopRatio <= 0.12f
    }

    fun formatDramaDesc(rawDesc: String?): String {
        if (rawDesc.isNullOrBlank()) return ""
        val plain = stripHtmlToCleanText(stripEmojis(rawDesc)).trim()
        if (plain.isEmpty()) return ""
        if (!CJK_REGEX.containsMatchIn(plain)) {
            val nonCjkParagraphs = plain.split(PARAGRAPH_SPLIT_REGEX)
                .map { cleanPunctuation(it) }
                .filter { it.isNotEmpty() }
            return nonCjkParagraphs.joinToString("\n\n")
        }

        val fullKey = if (plain.length <= 1600) plain else plain.take(1600).trim()
        HybridDramaTranslator.getCached(TranslationFieldKind.DESC, fullKey)?.let { return it }

        val paragraphs = plain.split(PARAGRAPH_SPLIT_REGEX)
            .map { it.trim() }
            .filter { it.isNotEmpty() }
        if (paragraphs.size > 1) {
            val formatted = paragraphs.mapNotNull { para ->
                formatSingleDescParagraph(para, enqueueOnline = false).takeIf { it.isNotBlank() }
            }
            val collapsed = mutableListOf<String>()
            var addedNotice = false
            for (item in formatted) {
                if (item == UNTRANSLATED_ARTICLE_NOTICE) {
                    if (!addedNotice) {
                        collapsed.add(item)
                        addedNotice = true
                    }
                } else if (addedNotice && (looksLikeUntranslatedPinyinWall(item) || looksLikeShortPinyinLine(item))) {
                    continue
                } else {
                    collapsed.add(item)
                }
            }
            val joinedFallback = collapsed.joinToString("\n\n")
            val enqueueFallback = if (joinedFallback == UNTRANSLATED_ARTICLE_NOTICE) "" else joinedFallback
            HybridDramaTranslator.enqueue(TranslationFieldKind.DESC, fullKey, enqueueFallback)
            return joinedFallback
        }
        return formatSingleDescParagraph(fullKey, enqueueOnline = true)
    }

    private fun formatSingleDescParagraph(desc: String, enqueueOnline: Boolean = true): String {
        if (desc.isEmpty()) return ""
        if (!CJK_REGEX.containsMatchIn(desc)) return cleanPunctuation(desc)

        HybridDramaTranslator.getCached(TranslationFieldKind.DESC, desc)?.let { return it }
        KNOWN_DRAMAS[desc]?.let { return it }

        fallbackDescMemo[desc]?.let { memo ->
            if (enqueueOnline) {
                val safeFb = if (memo == UNTRANSLATED_ARTICLE_NOTICE) "" else memo
                HybridDramaTranslator.enqueue(TranslationFieldKind.DESC, desc, safeFb)
            }
            return memo
        }
        var translated = desc
        for ((pattern, replacement) in KEYWORD_MAP) {
            translated = pattern.replace(translated, replacement)
        }
        for ((pattern, replacement) in COMMENT_PHRASE_MAP) {
            translated = pattern.replace(translated, replacement)
        }
        val remainingCjk = CJK_REGEX.findAll(translated).count()
        val totalCjk = CJK_REGEX.findAll(desc).count().coerceAtLeast(1)
        val fallback = if (remainingCjk.toFloat() / totalCjk.toFloat() > 0.55f) {
            if (totalCjk >= 24 && estimateCharCoverage(translated, totalCjk) < 0.55f) {
                UNTRANSLATED_ARTICLE_NOTICE
            } else {
                buildInstantTitleFallback(translated, alreadyKeywordMapped = true)
            }
        } else {
            cleanPunctuation(CJK_REGEX.replace(translated, " "))
        }
        memoPut(fallbackDescMemo, desc, fallback)
        if (enqueueOnline) {
            val safeFb = if (fallback == UNTRANSLATED_ARTICLE_NOTICE) "" else fallback
            HybridDramaTranslator.enqueue(TranslationFieldKind.DESC, desc, safeFb)
        }
        return fallback
    }

    private fun estimateCharCoverage(phraseMappedText: String, originalTotalCjk: Int): Float {
        if (originalTotalCjk <= 0) return 1f
        val remainingMatches = CJK_REGEX.findAll(phraseMappedText).toList()
        var matched = originalTotalCjk - remainingMatches.size
        for (match in remainingMatches) {
            val ch = match.value.firstOrNull() ?: continue
            if (CHAR_MAP.containsKey(ch) || ch in STOPWORD_CHARS) {
                matched++
            }
        }
        return matched.toFloat() / originalTotalCjk.toFloat()
    }

    fun formatCommentText(rawText: String?): String {
        if (rawText.isNullOrBlank()) return ""
        val text = stripHtmlToCleanText(stripEmojis(rawText)).replace(WHITESPACE_REGEX, " ").trim()
        if (text.isEmpty()) return ""
        if (!CJK_REGEX.containsMatchIn(text)) return cleanPunctuation(text)

        HybridDramaTranslator.getCached(TranslationFieldKind.COMMENT, text)?.let { return it }
        COMMON_COMMENTS[text]?.let { return it }

        fallbackCommentMemo[text]?.let { memo ->
            HybridDramaTranslator.enqueue(TranslationFieldKind.COMMENT, text, memo)
            return memo
        }
        val fallback = buildInstantCommentFallback(text)
        memoPut(fallbackCommentMemo, text, fallback)
        HybridDramaTranslator.enqueue(TranslationFieldKind.COMMENT, text, fallback)
        return fallback
    }

    private val REL_SEC_REGEX = Regex("""(\d+)\s*秒前""")
    private val REL_MIN_REGEX = Regex("""(\d+)\s*分钟前""")
    private val REL_HOUR_REGEX = Regex("""(\d+)\s*小时前""")
    private val REL_DAY_REGEX = Regex("""(\d+)\s*天前""")
    private val REL_WEEK_REGEX = Regex("""(\d+)\s*周前""")
    private val REL_MONTH_REGEX = Regex("""(\d+)\s*个?月前""")
    private val REL_YEAR_REGEX = Regex("""(\d+)\s*年前""")
    private val NON_ALNUM_REGEX = Regex("[^A-Za-z0-9]")
    private val WHITESPACE_REGEX = Regex("\\s+")
    private val PARAGRAPH_SPLIT_REGEX = Regex("\\n{2,}")
    private val HTML_SCRIPT_STYLE_REGEX = Regex("<(script|style)[^>]*>.*?</\\1>", setOf(RegexOption.IGNORE_CASE, RegexOption.DOT_MATCHES_ALL))
    private val HTML_BLOCK_BREAK_REGEX = Regex("</?(?:p|div|br|li|h[1-6]|blockquote|tr|section|article)\\b[^>]*>", RegexOption.IGNORE_CASE)
    private val HTML_TAG_REGEX = Regex("<[^>]+>")
    private val HTML_NUMERIC_ENTITY_REGEX = Regex("&#(?:x([0-9a-fA-F]+)|(\\d+));")
    private val ALPHA_DIGIT_BOUNDARY_REGEX = Regex("([A-Za-z])(\\d)|(\\d)([A-Za-z])")
    private val ASCII_PERIOD_NO_SPACE_REGEX = Regex("([A-Za-z])\\.([A-Za-z])")
    private val BRACKET_PUNCT_REGEX = Regex("[《》【】\\[\\]]")
    private val DOUBLE_QUOTE_REGEX = Regex("[“”]")
    private val SINGLE_QUOTE_REGEX = Regex("[‘’]")
    private val COMMA_PUNCT_REGEX = Regex("\\s*[、，,]+\\s*")
    private val PERIOD_PUNCT_REGEX = Regex("\\s*[。]+\\s*")
    private val COLON_PUNCT_REGEX = Regex("\\s*[:：]+\\s*")

    fun stripHtmlToCleanText(raw: String): String {
        if (raw.isEmpty()) return ""
        var text = raw
        if (text.indexOf('<') >= 0) {
            text = HTML_SCRIPT_STYLE_REGEX.replace(text, " ")
            text = HTML_BLOCK_BREAK_REGEX.replace(text, "\n\n")
            text = HTML_TAG_REGEX.replace(text, " ")
        }
        if (text.indexOf('&') >= 0) {
            text = text
                .replace("&nbsp;", " ", ignoreCase = true)
                .replace("&amp;", "&", ignoreCase = true)
                .replace("&lt;", "<", ignoreCase = true)
                .replace("&gt;", ">", ignoreCase = true)
                .replace("&quot;", "\"", ignoreCase = true)
                .replace("&apos;", "'", ignoreCase = true)
                .replace("&#39;", "'")
                .replace("&mdash;", " - ", ignoreCase = true)
                .replace("&ndash;", "-", ignoreCase = true)
                .replace("&hellip;", "...", ignoreCase = true)
            text = HTML_NUMERIC_ENTITY_REGEX.replace(text) { m ->
                val hex = m.groupValues[1]
                val dec = m.groupValues[2]
                val codePoint = when {
                    hex.isNotEmpty() -> hex.toIntOrNull(16)
                    dec.isNotEmpty() -> dec.toIntOrNull()
                    else -> null
                }
                if (codePoint != null && codePoint in 32..0x10FFFF) {
                    runCatching { String(Character.toChars(codePoint)) }.getOrDefault(" ")
                } else {
                    " "
                }
            }
        }
        return text
            .replace("\r\n", "\n")
            .replace('\r', '\n')
            .split('\n')
            .map { line -> line.replace(WHITESPACE_REGEX, " ").trim() }
            .joinToString("\n")
            .replace(Regex("\\n{3,}"), "\n\n")
            .trim()
    }

    fun formatRelativeTime(rawTime: String?): String {
        if (rawTime.isNullOrBlank()) return "Recently"
        val clean = stripEmojis(rawTime).trim()
        if (clean.isEmpty()) return "Recently"
        if (!CJK_REGEX.containsMatchIn(clean)) return clean
        return clean
            .replace("刚刚", "Just now")
            .replace("昨天", "Yesterday")
            .replace("前天", "2d ago")
            .replace(REL_SEC_REGEX, "$1s ago")
            .replace(REL_MIN_REGEX, "$1m ago")
            .replace(REL_HOUR_REGEX, "$1h ago")
            .replace(REL_DAY_REGEX, "$1d ago")
            .replace(REL_WEEK_REGEX, "$1w ago")
            .replace(REL_MONTH_REGEX, "$1mo ago")
            .replace(REL_YEAR_REGEX, "$1y ago")
            .let { result ->
                if (CJK_REGEX.containsMatchIn(result)) {
                    cleanPunctuation(CJK_REGEX.replace(result, " ")).ifBlank { "Recently" }
                } else {
                    result
                }
            }
    }

    private fun buildInstantCommentFallback(text: String): String {
        COMMON_COMMENTS[text]?.let { return it }
        var phrasePass = text
        for ((pattern, replacement) in COMMENT_PHRASE_MAP) {
            phrasePass = pattern.replace(phrasePass, replacement)
        }
        for ((pattern, replacement) in KEYWORD_MAP) {
            phrasePass = pattern.replace(phrasePass, replacement)
        }
        val mappedPass = CJK_REGEX.replace(phrasePass) { matchResult ->
            val ch = matchResult.value.firstOrNull()
            when {
                ch == null -> ""
                ch in STOPWORD_CHARS -> " "
                CHAR_MAP.containsKey(ch) -> " ${CHAR_MAP[ch]} "
                else -> " "
            }
        }
        val cleaned = cleanPunctuation(mappedPass)
        if (cleaned.length >= 3) {
            return cleaned.replaceFirstChar { ch ->
                if (ch.isLowerCase()) ch.titlecase(java.util.Locale.US) else ch.toString()
            }
        }
        val pinyin = transliterateHanToLatin(text)
        return if (pinyin.isNotBlank()) pinyin else cleanPunctuation(text)
    }

    private fun isGenericPlaceholderTitle(candidate: String, rawTitle: String): Boolean {
        val norm = candidate.trim()
        return (norm.equals("Short Drama", ignoreCase = true) || norm.equals("Drama", ignoreCase = true)) &&
            rawTitle.trim() != "短剧" && rawTitle.trim() != "剧"
    }

    private fun buildInstantTitleFallback(title: String, alreadyKeywordMapped: Boolean = false): String {
        val totalCjk = CJK_REGEX.findAll(title).count().coerceAtLeast(1)
        var phrasePass = title
        if (!alreadyKeywordMapped) {
            for ((pattern, replacement) in KEYWORD_MAP) {
                phrasePass = pattern.replace(phrasePass, replacement)
            }
        }
        var matchedChars = totalCjk - CJK_REGEX.findAll(phrasePass).count()
        val mappedPass = CJK_REGEX.replace(phrasePass) { matchResult ->
            val ch = matchResult.value.firstOrNull()
            val mapped = if (ch != null) CHAR_MAP[ch] else null
            when {
                mapped != null -> {
                    matchedChars++
                    " $mapped "
                }
                ch != null && ch in STOPWORD_CHARS -> {
                    matchedChars++
                    " "
                }
                else -> matchResult.value
            }
        }
        val coverage = matchedChars.toFloat() / totalCjk.toFloat()
        if (coverage >= 0.55f) {
            val cleaned = collapseDuplicateWords(cleanPunctuation(CJK_REGEX.replace(mappedPass, " ")))
            if (cleaned.isNotEmpty() && !isGenericPlaceholderTitle(cleaned, title)) {
                return cleaned
            }
        }

        // Avoid awkward half-pinyin + partial literal word mashups (e.g. "Hui Fu Shu Shi Zhong Qi Mortal Life"):
        // for very long low-coverage headlines (e.g. untranslated Chinese gossip articles), avoid a raw Pinyin wall.
        if (!alreadyKeywordMapped && totalCjk >= 20 && coverage < 0.45f) {
            val shortCode = (title.hashCode().toLong() and 0xFFFFL).toString(16).uppercase(Locale.ROOT).padStart(4, '0')
            return "Chinese Article #$shortCode"
        }
        val pinyin = collapseDuplicateWords(transliterateHanToLatin(title))
        if (pinyin.isNotEmpty() && !CJK_REGEX.containsMatchIn(pinyin)) {
            return pinyin
        }

        val partial = cleanPunctuation(CJK_REGEX.replace(mappedPass, " "))
        if (partial.isNotEmpty() && !isGenericPlaceholderTitle(partial, title)) return partial
        val shortCode = (title.hashCode().toLong() and 0xFFFFL).toString(16).uppercase(Locale.ROOT).padStart(4, '0')
        return "Drama #$shortCode"
    }

    private fun buildInstantTagFallback(tag: String): String {
        var translated = tag
        for ((pattern, replacement) in KEYWORD_MAP) {
            translated = pattern.replace(translated, replacement)
        }
        val mapped = CJK_REGEX.replace(translated) { m ->
            val ch = m.value.firstOrNull()
            val v = if (ch != null) CHAR_MAP[ch] else null
            if (v != null) " $v " else " "
        }
        val cleaned = cleanPunctuation(mapped)
        if (cleaned.isNotBlank()) return cleaned
        val pinyin = transliterateHanToLatin(tag)
        return if (pinyin.isNotBlank() && !CJK_REGEX.containsMatchIn(pinyin)) pinyin else "Drama"
    }

    private fun buildInstantAuthorFallback(author: String): String {
        val pinyin = transliterateHanToLatin(author)
            .replace(NON_ALNUM_REGEX, "")
            .take(24)
        if (pinyin.isNotBlank() && !CJK_REGEX.containsMatchIn(pinyin)) {
            return pinyin
        }
        val titleFallback = buildInstantTitleFallback(author)
            .replace(NON_ALNUM_REGEX, "")
            .take(24)
        if (titleFallback.isNotBlank() && !titleFallback.equals("ShortDrama", ignoreCase = true)) {
            return titleFallback
        }
        val shortCode = (author.hashCode().toLong() and 0xFFFFL).toString(16).uppercase(Locale.ROOT).padStart(4, '0')
        return "Creator$shortCode"
    }

    private val hanLatinTransliterator = object : ThreadLocal<Any?>() {}

    internal fun transliterateHanToLatin(text: String): String {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.Q) return ""
        return runCatching {
            val transliterator = (hanLatinTransliterator.get() as? android.icu.text.Transliterator)
                ?: android.icu.text.Transliterator.getInstance("Han-Latin; Latin-ASCII").also {
                    hanLatinTransliterator.set(it)
                }
            val raw = transliterator.transliterate(text).orEmpty()
            val spaced = ALPHA_DIGIT_BOUNDARY_REGEX.replace(raw) { m ->
                if (m.groupValues[1].isNotEmpty()) "${m.groupValues[1]} ${m.groupValues[2]}"
                else "${m.groupValues[3]} ${m.groupValues[4]}"
            }
            val cleaned = cleanPunctuation(CJK_REGEX.replace(spaced, " "))
            cleaned.split(WHITESPACE_REGEX)
                .filter { it.isNotBlank() }
                .joinToString(" ") { token ->
                    token.replaceFirstChar { ch ->
                        if (ch.isLowerCase()) ch.titlecase(java.util.Locale.US) else ch.toString()
                    }
                }
        }.getOrDefault("")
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
        return AuraSecurityGuard.maskSecretDomains(msg).ifBlank { "An unexpected error occurred." }
    }

    fun translateTitle(rawTitle: String?, id: Int = 0): String = formatDramaTitle(rawTitle)
    fun translateTag(rawTag: String?): String = formatDramaTag(rawTag)
    fun containsCjk(text: String): Boolean = CJK_REGEX.containsMatchIn(text)

    fun reverseSearchKeywords(englishQuery: String): List<String> {
        val q = englishQuery.trim().lowercase(Locale.ROOT)
        if (q.length < 2 || containsCjk(q)) return emptyList()
        val matches = linkedSetOf<String>()
        // Prioritize broad genre/trope tags ahead of cached full drama titles so general searches
        // like "wife", "romance", or "ceo" return full genre results instead of 1 cached title.
        KNOWN_TAGS.forEach { (cn, en) ->
            val enLower = en.lowercase(Locale.ROOT)
            if (enLower == q || enLower.contains(q) || q.contains(enLower)) {
                matches.add(cn)
            }
        }
        KNOWN_DRAMAS.forEach { (cn, en) ->
            val enLower = en.lowercase(Locale.ROOT)
            if (enLower.contains(q) || q.contains(enLower)) {
                matches.add(cn)
            }
        }
        HybridDramaTranslator.reverseLookupChineseTerms(q, limit = 3).forEach { matches.add(it) }
            if (enLower == q || enLower.contains(q) || q.contains(enLower)) {
                matches.add(cn)
            }
        }
        val words = q.split(WHITESPACE_REGEX).filter { it.length >= 3 }
        for (word in words) {
            KNOWN_TAGS.forEach { (cn, en) ->
                if (en.lowercase(Locale.ROOT).contains(word)) {
                    matches.add(cn)
                }
            }
        }
        return matches.take(3)
    }

    fun reverseTagLookup(englishOrSlugTag: String): String? =
        reverseTagLookupAll(englishOrSlugTag).firstOrNull()

    fun reverseTagLookupAll(englishOrSlugTag: String): List<String> {
        val norm = englishOrSlugTag.trim().lowercase(Locale.ROOT)
        if (norm.isEmpty() || containsCjk(norm)) return emptyList()
        val alias = TAG_DISPLAY_ALIASES[norm]?.lowercase(Locale.ROOT)
        val matches = linkedSetOf<String>()
        KNOWN_TAGS.entries.forEach { (cn, en) ->
            val enLower = en.lowercase(Locale.ROOT)
            if (enLower == norm || (alias != null && enLower == alias)) {
                matches.add(cn)
            }
        }
        TAG_DISPLAY_ALIASES.entries.forEach { (pinyinKey, en) ->
            if (pinyinKey == norm && !containsCjk(pinyinKey)) {
                val targetEn = en.lowercase(Locale.ROOT)
                KNOWN_TAGS.entries.forEach { (cn, knownEn) ->
                    if (knownEn.lowercase(Locale.ROOT) == targetEn) {
                        matches.add(cn)
                    }
                }
            }
        }
        return matches.toList()
    }

    fun stripEmojis(text: String): String {
        if (text.isEmpty()) return ""
        var needsStrip = false
        for (ch in text) {
            val code = ch.code
            if (ch.isSurrogate() ||
                code in 0x2300..0x23FF ||
                code in 0x2600..0x27BF ||
                code in 0x2B00..0x2BFF ||
                code == 0xFE0F ||
                code == 0x200D
            ) {
                needsStrip = true
                break
            }
        }
        if (!needsStrip) return text.trim()
        return buildString(text.length) {
            for (ch in text) {
                val code = ch.code
                if (!ch.isSurrogate() &&
                    code !in 0x2300..0x23FF &&
                    code !in 0x2600..0x27BF &&
                    code !in 0x2B00..0x2BFF &&
                    code != 0xFE0F &&
                    code != 0x200D
                ) {
                    append(ch)
                }
            }
        }.trim()
    }

    private fun collapseDuplicateWords(text: String): String {
        val tokens = text.split(WHITESPACE_REGEX).filter { it.isNotBlank() }
        if (tokens.size <= 1) return text
        val result = ArrayList<String>(tokens.size)
        for (token in tokens) {
            val normCur = token.trim(':', '.', ',', ';', '-', '!', '?').lowercase(Locale.ROOT)
            val prevNorm = result.lastOrNull()?.trim(':', '.', ',', ';', '-', '!', '?')?.lowercase(Locale.ROOT)
            if (normCur.isNotEmpty() && normCur == prevNorm) continue
            result.add(token)
        }
        // Also collapse repeated 2-word sequences like "Heaven Mortal Heaven Mortal" -> "Heaven Mortal"
        var i = 0
        val dedupedBigrams = ArrayList<String>(result.size)
        while (i < result.size) {
            if (i + 3 < result.size &&
                result[i].trim(':', '.', ',', ';', '-', '!', '?').equals(result[i + 2].trim(':', '.', ',', ';', '-', '!', '?'), ignoreCase = true) &&
                result[i + 1].trim(':', '.', ',', ';', '-', '!', '?').equals(result[i + 3].trim(':', '.', ',', ';', '-', '!', '?'), ignoreCase = true)
            ) {
                dedupedBigrams.add(result[i])
                dedupedBigrams.add(result[i + 1])
                i += 4
            } else {
                dedupedBigrams.add(result[i])
                i++
            }
        }
        return dedupedBigrams.joinToString(" ").trim()
    }

    private fun cleanPunctuation(text: String): String {
        val withSpacedPeriods = ASCII_PERIOD_NO_SPACE_REGEX.replace(text, "$1. $2")
        return withSpacedPeriods
            .replace(BRACKET_PUNCT_REGEX, "")
            .replace(DOUBLE_QUOTE_REGEX, "\"")
            .replace(SINGLE_QUOTE_REGEX, "'")
            .replace(COMMA_PUNCT_REGEX, ", ")
            .replace(PERIOD_PUNCT_REGEX, ". ")
            .replace(COLON_PUNCT_REGEX, ": ")
            .replace("AIShort", "AI Short")
            .replace(WHITESPACE_REGEX, " ")
            .trim(' ', ':', '.', ',', ';', '-', '#', '(', ')', '（', '）')
    }
}
