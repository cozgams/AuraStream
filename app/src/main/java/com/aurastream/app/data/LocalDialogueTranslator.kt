package com.aurastream.app.data

import java.util.Locale
import kotlin.math.abs

/**
 * Pure-Kotlin conversational drama dialogue translator & emotion classifier for local-first,
 * zero-key English voice dubbing. Never emits emojis or viewer-comment boilerplate.
 *
 * This App Created by AAA. All rights reserved.
 */
object LocalDialogueTranslator {

    private val CJK_ANY_REGEX = Regex("[\\u3040-\\u30FF\\u3400-\\u4DBF\\u4E00-\\u9FFF\\uAC00-\\uD7AF\\uF900-\\uFAFF]")
    private val CHINESE_CHAR_REGEX = Regex("[\\u3400-\\u4DBF\\u4E00-\\u9FFF\\uF900-\\uFAFF]")
    private val MULTI_SPACE_REGEX = Regex("\\s+")

    private val EXACT_LINES: Map<String, String> = mapOf(
        // Core drama greetings & openings
        "你好" to "Hello.",
        "你好吗" to "How are you?",
        "早上好" to "Good morning.",
        "晚上好" to "Good evening.",
        "晚安" to "Good night.",
        "你终于来了" to "You're finally here.",
        "我回来了" to "I'm back.",
        "欢迎回来" to "Welcome back.",
        "好久不见" to "Long time no see.",
        "你是谁" to "Who are you?",
        "你是什么人" to "Who are you?",
        "你怎么会在这里" to "How are you here?",
        "你怎么来了" to "Why did you come here?",

        // Apologies, gratitude, pleas
        "对不起" to "I'm sorry.",
        "抱歉" to "I'm sorry.",
        "实在对不起" to "I'm really sorry.",
        "是我错了" to "It was my fault.",
        "我错了" to "I was wrong.",
        "原谅我" to "Forgive me.",
        "请原谅我" to "Please forgive me.",
        "没关系" to "It's okay.",
        "没事" to "It's nothing.",
        "我没事" to "I'm fine.",
        "你没事吧" to "Are you okay?",
        "你还好吗" to "Are you alright?",
        "谢谢" to "Thank you.",
        "谢谢你" to "Thank you.",
        "多谢" to "Thanks.",
        "不用谢" to "You're welcome.",
        "不客气" to "Don't mention it.",
        "拜托了" to "Please.",
        "求你了" to "I'm begging you.",
        "求求你" to "Please, I beg you!",

        // Urgency, imperatives, confrontation
        "别走" to "Don't leave!",
        "不要走" to "Don't go!",
        "别离开我" to "Don't leave me!",
        "等一下" to "Wait a second!",
        "等一等" to "Wait a moment!",
        "等等" to "Hold on!",
        "站住" to "Stop right there!",
        "停下" to "Stop!",
        "住手" to "Stop it!",
        "放开我" to "Let go of me!",
        "松手" to "Let go!",
        "别碰我" to "Don't touch me!",
        "滚开" to "Get away from me!",
        "滚出去" to "Get out of here!",
        "出去" to "Get out!",
        "闭嘴" to "Shut up!",
        "别说话" to "Don't say a word.",
        "听我说" to "Listen to me.",
        "听我解释" to "Listen to my explanation.",
        "你听我解释" to "Let me explain!",
        "看着我" to "Look at me.",
        "相信我" to "Trust me.",
        "别怕" to "Don't be afraid.",
        "别担心" to "Don't worry.",
        "小心" to "Be careful!",
        "快点" to "Hurry up!",
        "快走" to "Go quickly!",
        "走吧" to "Let's go.",
        "跟我来" to "Come with me.",
        "救命" to "Help me!",
        "救救我" to "Save me!",
        "冷静点" to "Calm down.",
        "你冷静一下" to "Calm down for a second.",

        // Shock, denial, questions
        "什么" to "What?",
        "什么意思" to "What do you mean?",
        "你在说什么" to "What are you talking about?",
        "你在干什么" to "What are you doing?",
        "发生了什么" to "What happened?",
        "发生什么事了" to "What happened?",
        "怎么了" to "What's wrong?",
        "怎么回事" to "What's going on?",
        "这到底是怎么回事" to "What on earth is going on?",
        "为什么" to "Why?",
        "怎么会" to "How could this be?",
        "怎么可能" to "How is that possible?",
        "不可能" to "No way!",
        "我不相信" to "I don't believe it.",
        "我不信" to "I don't buy it.",
        "不会吧" to "No way, really?",
        "真的吗" to "Really?",
        "是真的" to "It's true.",
        "不是这样的" to "It's not like that.",
        "不是我" to "It wasn't me.",
        "我不知道" to "I don't know.",
        "我明白了" to "I understand.",
        "我懂了" to "I get it.",
        "知道了" to "Got it.",
        "好的" to "Okay.",
        "好吧" to "Alright.",
        "当然" to "Of course.",
        "当然不是" to "Of course not.",
        "没错" to "That's right.",
        "对" to "Yes.",
        "是的" to "Yes, that's right.",
        "不是" to "No.",
        "没有" to "I don't.",

        // Romance, family & corporate short-drama staples
        "我爱你" to "I love you.",
        "我喜欢你" to "I like you.",
        "我恨你" to "I hate you.",
        "我想你" to "I miss you.",
        "嫁给我" to "Marry me.",
        "我们离婚吧" to "Let's get a divorce.",
        "我不会放过你的" to "I won't let you get away with this!",
        "你别后悔" to "Don't regret this.",
        "你会后悔的" to "You'll regret this.",
        "算了" to "Forget it.",
        "就这样吧" to "Let's leave it at that.",
        "你疯了吗" to "Have you lost your mind?",
        "你敢" to "How dare you!",
        "太好了" to "That's great!",
        "太迟了" to "It's too late.",
        "来不及了" to "It's too late now.",
        "大事不好了" to "Something terrible happened!",
        "快叫救护车" to "Call an ambulance right now!",
        "快报警" to "Call the police!",

        // Japanese common drama lines
        "大丈夫" to "Are you okay?",
        "ありがとう" to "Thank you.",
        "ありがとうございます" to "Thank you very much.",
        "ごめんなさい" to "I'm sorry.",
        "すみません" to "Excuse me.",
        "何ですか" to "What is it?",
        "ちょっと待って" to "Wait a moment!",
        "助けて" to "Help me!",
        "愛してる" to "I love you.",
        "行かないで" to "Don't go!",
        "本当ですか" to "Really?",
        "わかりました" to "I understand.",

        // Korean common drama lines
        "괜찮아" to "Are you okay?",
        "괜찮아요" to "I'm okay.",
        "미안해" to "I'm sorry.",
        "미안해요" to "I'm really sorry.",
        "고마워" to "Thank you.",
        "고마워요" to "Thank you.",
        "감사합니다" to "Thank you very much.",
        "사랑해" to "I love you.",
        "가지마" to "Don't leave!",
        "누구야" to "Who are you?",
        "왜 그래" to "What's wrong?",
        "진짜" to "Really?",
        "잠깐만" to "Wait a second!"
    )

    // Ordered longest-first conversational clauses and expressions
    private val PHRASE_PATTERNS: List<Pair<Regex, String>> = listOf(
        // Multi-word sentence patterns
        Regex("到底发生了什么事?") to "what on earth happened ",
        Regex("发生了什么事?") to "what happened ",
        Regex("这到底是怎么回事") to "what on earth is going on ",
        Regex("到底怎么回事") to "what is really going on ",
        Regex("怎么回事") to "what's going on ",
        Regex("怎么可能") to "how is that possible ",
        Regex("怎么会这样") to "how could this happen ",
        Regex("凭什么") to "by what right ",
        Regex("为什么这么说") to "why say that ",
        Regex("为什么要这样") to "why do this ",
        Regex("你听我解释") to "let me explain ",
        Regex("听我解释") to "listen to my explanation ",
        Regex("听我说一句?") to "listen to me ",
        Regex("不用解释了") to "no need to explain ",
        Regex("我早就知道了?") to "I knew it long ago ",
        Regex("你早就知道") to "you already knew ",
        Regex("我早就说过") to "I told you before ",
        Regex("我不会放过你") to "I won't let you off ",
        Regex("不会放过") to "won't spare ",
        Regex("不会让你") to "won't let you ",
        Regex("我向你道歉") to "I apologize to you ",
        Regex("跟你没关系") to "none of your business ",
        Regex("跟我没关系") to "nothing to do with me ",
        Regex("关你什么事") to "none of your business ",
        Regex("太不像话了") to "that's outrageous ",
        Regex("开什么玩笑") to "are you kidding me ",
        Regex("别开玩笑了") to "stop joking ",
        Regex("没问题") to "no problem ",
        Regex("没关系") to "it's okay ",
        Regex("不要紧") to "it doesn't matter ",
        Regex("对不起") to "I'm sorry ",
        Regex("实在抱歉") to "really sorry ",
        Regex("谢谢你") to "thank you ",
        Regex("拜托你") to "please I beg you ",
        Regex("求求你") to "please I beg you ",
        Regex("对吧|是不是") to "isn't that right ",
        Regex("有没有") to "do you have ",
        Regex("知不知道") to "do you know ",
        Regex("明白了吗") to "do you understand ",
        Regex("听懂了吗") to "did you hear me ",
        Regex("准备好了吗?") to "ready ",
        Regex("怎么了") to "what's wrong ",
        Regex("在哪里|在哪儿") to "where ",
        Regex("什么时候") to "when ",
        Regex("多少钱") to "how much money ",
        Regex("几岁") to "how old ",

        // Subjects + verbs
        Regex("我们之间") to "between us ",
        Regex("我们一起") to "we together ",
        Regex("我只是") to "I just ",
        Regex("我不是") to "I'm not ",
        Regex("我没有") to "I didn't ",
        Regex("我不能") to "I can't ",
        Regex("我不会") to "I won't ",
        Regex("我不敢") to "I don't dare ",
        Regex("我不想") to "I don't want to ",
        Regex("不知道") to "don't know ",
        Regex("不明白") to "don't understand ",
        Regex("不相信") to "don't believe ",
        Regex("不喜欢") to "don't like ",
        Regex("不可以") to "you can't ",
        Regex("不需要") to "don't need ",
        Regex("差不多") to "almost ",
        Regex("一点点?") to "a little ",
        Regex("一下子") to "all at once ",
        Regex("等一下|等一等") to "wait a moment ",
        Regex("等我") to "wait for me ",
        Regex("跟我来") to "follow me ",
        Regex("跟我走") to "come with me ",
        Regex("带我走") to "take me away ",
        Regex("送我回去") to "take me back ",
        Regex("回去吧") to "let's go back ",
        Regex("进来吧") to "come in ",
        Regex("坐下吧") to "sit down ",
        Regex("站起来") to "stand up ",
        Regex("转过去") to "turn around ",
        Regex("转过来") to "turn back ",

        // Titles & roles in drama dialogue
        Regex("董事长") to "Chairman ",
        Regex("总经理") to "General Manager ",
        Regex("总裁") to "CEO ",
        Regex("少爷") to "Young Master ",
        Regex("大小姐") to "Miss ",
        Regex("小姐") to "Miss ",
        Regex("夫人") to "Madam ",
        Regex("太太") to "Ma'am ",
        Regex("先生") to "Sir ",
        Regex("医生|大夫") to "Doctor ",
        Regex("护士") to "Nurse ",
        Regex("警察") to "Officer ",
        Regex("律师") to "Attorney ",
        Regex("助理|秘书") to "Assistant ",
        Regex("保镖") to "bodyguard ",
        Regex("爸爸|父亲") to "Dad ",
        Regex("妈妈|母亲") to "Mom ",
        Regex("爷爷") to "Grandpa ",
        Regex("奶奶") to "Grandma ",
        Regex("哥哥") to "brother ",
        Regex("姐姐") to "sister ",
        Regex("弟弟") to "little brother ",
        Regex("妹妹") to "little sister ",
        Regex("老公") to "honey ",
        Regex("老婆") to "dear ",
        Regex("朋友") to "friend ",
        Regex("同学") to "classmate ",
        Regex("同事") to "colleague ",
        Regex("老板") to "boss ",
        Regex("老师") to "teacher ",

        // Common drama nouns, states, adjectives
        Regex("结婚") to "get married ",
        Regex("离婚") to "divorce ",
        Regex("订婚") to "engaged ",
        Regex("分手") to "break up ",
        Regex("婚礼") to "wedding ",
        Regex("戒指") to "ring ",
        Regex("合同|协议") to "contract ",
        Regex("签字") to "sign it ",
        Regex("公司") to "company ",
        Regex("集团") to "corporation ",
        Regex("办公室") to "office ",
        Regex("会议室") to "meeting room ",
        Regex("医院") to "hospital ",
        Regex("手术") to "surgery ",
        Regex("抢救") to "emergency care ",
        Regex("机场") to "airport ",
        Regex("酒店") to "hotel ",
        Regex("家里|家中") to "at home ",
        Regex("学校") to "school ",
        Regex("真相") to "the truth ",
        Regex("秘密") to "secret ",
        Regex("证据") to "evidence ",
        Regex("消息") to "news ",
        Regex("电话") to "phone call ",
        Regex("手机") to "phone ",
        Regex("照片") to "photo ",
        Regex("视频") to "video ",
        Regex("礼物") to "gift ",
        Regex("钥匙") to "key ",
        Regex("机会") to "chance ",
        Regex("危险") to "danger ",
        Regex("安全") to "safe ",
        Regex("麻烦") to "trouble ",
        Regex("误会") to "misunderstanding ",
        Regex("后悔") to "regret ",
        Regex("委屈") to "wronged ",
        Regex("伤心|难过") to "heartbroken ",
        Regex("生气") to "angry ",
        Regex("害怕") to "scared ",
        Regex("紧张") to "nervous ",
        Regex("开心|高兴") to "happy ",
        Regex("幸福") to "happy ",
        Regex("满意") to "satisfied ",
        Regex("放心") to "rest assured ",
        Regex("冷静") to "calm down ",
        Regex("勇敢") to "brave ",
        Regex("聪明") to "smart ",
        Regex("善良") to "kind ",

        // Common drama verbs & adverbs
        Regex("终于") to "finally ",
        Regex("已经") to "already ",
        Regex("还没|还没有") to "not yet ",
        Regex("马上|立刻") to "right now ",
        Regex("现在") to "now ",
        Regex("今天") to "today ",
        Regex("明天") to "tomorrow ",
        Regex("昨天") to "yesterday ",
        Regex("以前|曾经") to "before ",
        Regex("以后|将来") to "later ",
        Regex("永远") to "forever ",
        Regex("一直") to "always ",
        Regex("突然") to "suddenly ",
        Regex("其实") to "actually ",
        Regex("真的") to "really ",
        Regex("确实") to "indeed ",
        Regex("当然") to "of course ",
        Regex("一定") to "definitely ",
        Regex("必须") to "must ",
        Regex("应该") to "should ",
        Regex("可以") to "can ",
        Regex("可能") to "maybe ",
        Regex("大概") to "probably ",
        Regex("因为") to "because ",
        Regex("所以") to "so ",
        Regex("但是|可是") to "but ",
        Regex("如果|要是") to "if ",
        Regex("虽然") to "although ",
        Regex("就算|哪怕") to "even if ",
        Regex("为了") to "for ",
        Regex("关于") to "about ",
        Regex("除了") to "except ",
        Regex("然后") to "then ",
        Regex("难道") to "could it be that ",
        Regex("原来") to "so it turns out ",
        Regex("简直") to "simply ",
        Regex("根本") to "not at all ",
        Regex("故意") to "on purpose ",
        Regex("小心") to "be careful ",
        Regex("保护") to "protect ",
        Regex("照顾") to "take care of ",
        Regex("帮忙|帮助") to "help ",
        Regex("拯救|救") to "save ",
        Regex("放弃") to "give up ",
        Regex("坚持") to "hold on ",
        Regex("离开") to "leave ",
        Regex("回来") to "come back ",
        Regex("过去") to "go over ",
        Regex("出来") to "come out ",
        Regex("进去") to "go inside ",
        Regex("找到") to "find ",
        Regex("看见|看到") to "see ",
        Regex("听说") to "heard ",
        Regex("告诉") to "tell ",
        Regex("回答") to "answer ",
        Regex("保证") to "promise ",
        Regex("答应") to "agree ",
        Regex("拒绝") to "refuse ",
        Regex("选择") to "choose ",
        Regex("改变") to "change ",
        Regex("解决") to "solve ",
        Regex("调查") to "investigate ",
        Regex("怀疑") to "suspect ",
        Regex("欺骗|骗") to "deceive ",
        Regex("背叛") to "betray ",
        Regex("伤害") to "hurt ",
        Regex("原谅") to "forgive ",
        Regex("道歉") to "apologize ",
        Regex("惩罚") to "punish ",
        Regex("报仇") to "take revenge ",
        Regex("证明") to "prove ",
        Regex("记得") to "remember ",
        Regex("忘记|忘了") to "forget ",
        Regex("喜欢") to "like ",
        Regex("讨厌") to "hate ",
        Regex("需要") to "need ",
        Regex("想要") to "want ",
        Regex("希望") to "hope ",
        Regex("感觉|觉得") to "feel ",
        Regex("认为|以为") to "thought ",
        Regex("知道") to "know ",
        Regex("认识") to "know ",
        Regex("理解|明白") to "understand ",
        Regex("不要|别") to "don't ",
        Regex("不能") to "can't ",
        Regex("不会") to "won't ",
        Regex("没有") to "haven't ",
        Regex("不是") to "not ",
        Regex("你们") to "you all ",
        Regex("我们") to "we ",
        Regex("他们") to "they ",
        Regex("她们") to "they ",
        Regex("大家") to "everyone ",
        Regex("有人") to "someone ",
        Regex("没人") to "nobody ",
        Regex("自己") to "myself ",
        Regex("别人") to "others ",
        Regex("什么") to "what ",
        Regex("怎么") to "how ",
        Regex("为什么") to "why ",
        Regex("哪里|哪儿") to "where ",
        Regex("哪个") to "which ",
        Regex("这样") to "like this ",
        Regex("那样") to "like that ",
        Regex("这个|这") to "this ",
        Regex("那个|那") to "that ",
        Regex("这些") to "these ",
        Regex("那些") to "those ",
        Regex("这里|这儿") to "here ",
        Regex("那里|那儿") to "there "
    )

    private val SINGLE_CHAR_GLOSS: Map<Char, String> = mapOf(
        '我' to "I",
        '你' to "you",
        '您' to "you",
        '他' to "he",
        '她' to "she",
        '它' to "it",
        '是' to "is",
        '有' to "have",
        '在' to "at",
        '来' to "come",
        '去' to "go",
        '走' to "go",
        '跑' to "run",
        '停' to "stop",
        '看' to "look",
        '听' to "listen",
        '说' to "say",
        '讲' to "speak",
        '问' to "ask",
        '找' to "find",
        '等' to "wait",
        '给' to "give",
        '拿' to "take",
        '带' to "bring",
        '放' to "let",
        '打' to "hit",
        '死' to "die",
        '活' to "live",
        '救' to "save",
        '帮' to "help",
        '爱' to "love",
        '恨' to "hate",
        '怕' to "fear",
        '哭' to "cry",
        '笑' to "smile",
        '想' to "want",
        '要' to "want",
        '懂' to "understand",
        '信' to "trust",
        '怪' to "blame",
        '好' to "good",
        '坏' to "bad",
        '快' to "fast",
        '慢' to "slow",
        '大' to "big",
        '小' to "small",
        '多' to "many",
        '少' to "few",
        '真' to "real",
        '假' to "fake",
        '新' to "new",
        '旧' to "old",
        '对' to "right",
        '错' to "wrong",
        '钱' to "money",
        '家' to "home",
        '人' to "person",
        '心' to "heart",
        '话' to "words",
        '事' to "thing",
        '天' to "day",
        '年' to "year",
        '车' to "car",
        '门' to "door",
        '手' to "hand",
        '眼' to "eyes",
        '泪' to "tears",
        '血' to "blood",
        '命' to "life",
        '梦' to "dream",
        '谁' to "who",
        '吧' to "",
        '吗' to "",
        '呢' to "",
        '啊' to "",
        '呀' to "",
        '哦' to "",
        '嗯' to "",
        '嘛' to "",
        '啦' to "",
        '罢' to "",
        '的' to "",
        '了' to "",
        '着' to "",
        '过' to "",
        '地' to "",
        '得' to "",
        '把' to "",
        '被' to "",
        '和' to "and",
        '跟' to "with",
        '向' to "to",
        '为' to "for",
        '从' to "from",
        '到' to "to",
        '都' to "all",
        '也' to "also",
        '还' to "still",
        '就' to "just",
        '才' to "only then",
        '又' to "again",
        '很' to "very",
        '太' to "too",
        '最' to "most",
        '别' to "don't",
        '不' to "not",
        '没' to "no"
    )

    private val JAPANESE_PHRASES: List<Pair<Regex, String>> = listOf(
        Regex("ありがとう") to "thank you ",
        Regex("すみません") to "excuse me ",
        Regex("ごめん") to "sorry ",
        Regex("大丈夫") to "okay ",
        Regex("待って") to "wait ",
        Regex("助けて") to "help me ",
        Regex("愛してる") to "I love you ",
        Regex("本当") to "really ",
        Regex("何") to "what ",
        Regex("なぜ|どうして") to "why ",
        Regex("だれ|誰") to "who ",
        Regex("どこ") to "where ",
        Regex("いつ") to "when ",
        Regex("行かないで") to "don't go ",
        Regex("やめて") to "stop it ",
        Regex("お願い") to "please ",
        Regex("すごい") to "amazing ",
        Regex("無理") to "impossible "
    )

    private val KOREAN_PHRASES: List<Pair<Regex, String>> = listOf(
        Regex("감사합니다|고마워요?") to "thank you ",
        Regex("미안해요?|죄송합니다") to "I'm sorry ",
        Regex("괜찮아요?") to "it's okay ",
        Regex("잠깐만요?") to "wait a second ",
        Regex("가지마요?") to "don't leave ",
        Regex("사랑해요?") to "I love you ",
        Regex("싫어요?") to "no ",
        Regex("좋아요?") to "good ",
        Regex("진짜요?") to "really ",
        Regex("누구세요|누구야") to "who are you ",
        Regex("왜요?") to "why ",
        Regex("뭐야|뭐예요") to "what is it ",
        Regex("어디야|어디예요") to "where ",
        Regex("도와주세요") to "please help me ",
        Regex("안돼요?") to "no, stop "
    )

    /**
     * Translates a spoken subtitle line to crisp, speakable ASCII English dialogue.
     * Preserves already-English lines untouched (minus stage brackets/emojis).
     */
    fun translateSpokenDialogueToEnglish(rawText: String?): String {
        if (rawText.isNullOrBlank()) return ""
        val stripped = DramaTranslator.stripEmojis(rawText)
            .replace(Regex("\\[[^\\]]*]"), " ")
            .replace(Regex("\\([^)]*\\)"), " ")
            .replace("…", "...")
            .replace("。", ".")
            .replace("，", ", ")
            .replace("、", ", ")
            .replace("？", "?")
            .replace("！", "!")
            .replace("：", ": ")
            .replace("“", "\"")
            .replace("”", "\"")
            .replace("‘", "'")
            .replace("’", "'")
            .replace(MULTI_SPACE_REGEX, " ")
            .trim()
        if (stripped.isEmpty()) return ""
        if (!CJK_ANY_REGEX.containsMatchIn(stripped)) {
            return normalizeEnglishSentence(stripped)
        }

        // 1. Exact dialogue line lookup (trim trailing punctuation for canonical matching, preserve ending mark)
        val trailingPunct = stripped.takeLastWhile { it in charArrayOf('!', '?', '.', ',', '！', '？', '。') }
        val lastMark = trailingPunct.lastOrNull()
        val bareCore = stripped.trimEnd(' ', '.', ',', '!', '?', ':', ';', '！', '？', '。', '，', '：')
        EXACT_LINES[bareCore]?.let { exact ->
            return when (lastMark) {
                '?', '？' -> if (exact.endsWith("?")) exact else exact.trimEnd('.', '!') + "?"
                '!', '！' -> if (exact.endsWith("!")) exact else exact.trimEnd('.', '?') + "!"
                else -> exact
            }
        }

        // 2. Clause & phrase translation pass
        var working = bareCore
        for ((pattern, repl) in PHRASE_PATTERNS) {
            working = pattern.replace(working, repl)
        }
        for ((pattern, repl) in JAPANESE_PHRASES) {
            working = pattern.replace(working, repl)
        }
        for ((pattern, repl) in KOREAN_PHRASES) {
            working = pattern.replace(working, repl)
        }

        // 3. Single Chinese character gloss pass for remaining characters
        working = CHINESE_CHAR_REGEX.replace(working) { m ->
            val ch = m.value.firstOrNull()
            val mapped = if (ch != null) SINGLE_CHAR_GLOSS[ch] else null
            if (mapped.isNullOrEmpty()) " " else " $mapped "
        }

        // 4. Remove any lingering CJK / Kana / Hangul characters so English TTS never chokes or speaks raw Pinyin
        working = CJK_ANY_REGEX.replace(working, " ")
        working = working
            .replace(Regex("not\\s+will\\b", RegexOption.IGNORE_CASE), "won't")
            .replace(Regex("I\\s+is\\b", RegexOption.IGNORE_CASE), "I am")
            .replace(Regex("you\\s+is\\b", RegexOption.IGNORE_CASE), "you are")
            .replace(Regex("we\\s+is\\b", RegexOption.IGNORE_CASE), "we are")
            .replace(Regex("\\bis\\s+not\\b", RegexOption.IGNORE_CASE), "isn't")
            .replace(Regex("\\bdon't\\s+not\\b", RegexOption.IGNORE_CASE), "don't")
            .replace(Regex("\\bwho\\s+is\\s+you\\b", RegexOption.IGNORE_CASE), "who are you")

        val englishBody = normalizeEnglishSentence(working + trailingPunct)
        if (englishBody.any { it.isLetterOrDigit() }) {
            return englishBody
        }

        // Last resort when a line consists purely of unrecognized proper noun/onomatopoeia
        val wasQuestion = stripped.endsWith("?") || stripped.contains("吗") || stripped.contains("呢")
        val wasExclaim = stripped.endsWith("!")
        return when {
            wasQuestion -> "What?"
            wasExclaim -> "Hey!"
            else -> ""
        }
    }

    /**
     * Infers dramatic delivery emotion (`neutral`, `angry`, `excited`, `sad`, `whisper`, `gentle`)
     * from punctuation, dialogue wording, and optional local PCM acoustic RMS energy ratio.
     */
    fun inferDialogueEmotion(
        rawText: String,
        translatedEnglish: String,
        acousticEnergyRatio: Float = 1.0f
    ): String {
        val en = translatedEnglish.lowercase(Locale.US)
        val combined = "$rawText $en"

        if (acousticEnergyRatio < 0.48f ||
            "whisper" in en ||
            "quiet" in en ||
            "shh" in en ||
            "小声" in rawText ||
            "嘘" in rawText ||
            (translatedEnglish.endsWith("...") && en.length < 36)
        ) {
            return "whisper"
        }

        if ("get out" in en ||
            "shut up" in en ||
            "don't touch" in en ||
            "dare you" in en ||
            "hate you" in en ||
            "won't let you" in en ||
            "regret this" in en ||
            "lost your mind" in en ||
            "滚" in rawText ||
            "闭嘴" in rawText ||
            "放开" in rawText ||
            "你敢" in rawText ||
            (acousticEnergyRatio >= 1.38f && ("!" in rawText || "!" in translatedEnglish))
        ) {
            return "angry"
        }

        if ("sorry" in en ||
            "forgive" in en ||
            "heartbroken" in en ||
            "cry" in en ||
            "tears" in en ||
            "don't leave" in en ||
            "divorce" in en ||
            "hurt" in en ||
            "miss you" in en ||
            "对不起" in rawText ||
            "难过" in rawText ||
            "伤心" in rawText ||
            "哭" in rawText
        ) {
            return "sad"
        }

        if ("hurry" in en ||
            "help me" in en ||
            "save me" in en ||
            "ambulance" in en ||
            "terrible" in en ||
            "great!" in en ||
            "!" in translatedEnglish ||
            acousticEnergyRatio >= 1.32f
        ) {
            return "excited"
        }

        if ("love you" in en ||
            "thank you" in en ||
            "it's okay" in en ||
            "don't worry" in en ||
            "rest assured" in en ||
            "sweet" in en ||
            "please" in en
        ) {
            return "gentle"
        }

        return "neutral"
    }

    private fun normalizeEnglishSentence(raw: String): String {
        val collapsed = raw
            .replace(Regex("\\s+([,.!?;:])"), "$1")
            .replace(Regex("([,!?])([A-Za-z])"), "$1 $2")
            .replace(MULTI_SPACE_REGEX, " ")
            .trim(' ', ',', ';', ':', '-')
        if (collapsed.isEmpty()) return ""
        val capitalized = collapsed.replaceFirstChar { ch ->
            if (ch.isLowerCase()) ch.titlecase(Locale.US) else ch.toString()
        }
        return if (capitalized.last() in charArrayOf('.', '!', '?')) capitalized else "$capitalized."
    }
}
