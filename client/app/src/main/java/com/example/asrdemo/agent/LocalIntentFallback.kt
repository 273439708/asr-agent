package com.example.asrdemo.agent

/**
 * 端侧离线兜底:云端 /chat 超时或异常时,用关键词/正则在本地匹配座舱全部 9 个工具
 * (空调温度·开关 / 座椅加热 / 车窗 / 媒体播放·音量·暂停 / 查找POI / 导航),与 server tools.py 一一对齐,
 * 保证断网也能完成常用座舱操作。
 *
 * 仅覆盖单意图、参数明确的高频说法;复杂/多意图/越界判断仍依赖云端 LLM。
 * 返回结构与 AgentApiClient 对齐(AgentReply),上层 UI 渲染逻辑无需区分来源。
 * 注:find_nearby 断网无地图 API,沿用 server 的同款模拟 POI 结果,仅供链路演示。
 */
object LocalIntentFallback {

    private val NUM = Regex("(\\d+)")
    // 轻量中文数字(覆盖座舱档位/温度/开度/音量常见量级 0-100)
    private val CN_DIGIT = mapOf(
        '零' to 0, '一' to 1, '二' to 2, '两' to 2, '三' to 3, '四' to 4,
        '五' to 5, '六' to 6, '七' to 7, '八' to 8, '九' to 9,
    )
    private val CN_NUM = Regex("[零一二两三四五六七八九十百]+")
    // 相对量词噪声:剥离后再做中文数字解析,避免「一点/一些」里的「一」被当成 1
    private val CN_NOISE = Regex("一(点|些|下|会儿?|阵|丢丢)")
    // 显式百分比口语:「百分之五十」→50。必须先于 firstNumber,否则「百」会被 cnToInt 当成 100
    private val PERCENT = Regex("百分之([0-9零一二两三四五六七八九十百]+)")
    private val WINDOWS = listOf("主驾", "副驾", "左后", "右后", "全部")
    private val POI_CATEGORIES = listOf("加油站", "充电站", "餐厅", "停车场", "超市")
    // 与 server tools.py find_nearby 的模拟结果保持一致
    private val POI_FAKE = mapOf(
        "加油站" to listOf("中石化(人民路站) 1.2km", "中石油(解放路站) 2.0km"),
        "充电站" to listOf("特来电快充站 0.8km", "国家电网充电站 1.5km"),
        "餐厅" to listOf("海底捞(万达店) 0.5km", "肯德基(中心广场店) 0.9km"),
        "停车场" to listOf("万达广场地下停车场 0.3km", "市民中心停车场 1.1km"),
        "超市" to listOf("永辉超市 0.6km", "沃尔玛 1.8km"),
    )

    /** 命中返回结构化结果;无法识别返回 null,交由上层提示。 */
    fun match(text: String): AgentReply? {
        val t = text.trim()
        return climatePower(t) ?: climate(t) ?: seatHeating(t) ?: window(t) ?: media(t)
            ?: findNearby(t) ?: navigate(t)
    }

    private fun reply(name: String, args: String, result: String) =
        AgentReply(
            reply = result,
            toolCalls = listOf(AgentToolCall(name, args, result)),
            changes = emptyList(),
        )

    /** 取文本中第一个数字,阿拉伯优先,其次中文数字(先剥离「一点」类噪声)。 */
    private fun firstNumber(t: String): Int? {
        NUM.find(t)?.groupValues?.get(1)?.toIntOrNull()?.let { return it }
        val cleaned = t.replace(CN_NOISE, "")
        return CN_NUM.find(cleaned)?.value?.let { cnToInt(it) }
    }

    /** 中文数字 → Int:支持 八 / 十 / 十八 / 二十 / 二十四 / 一百 等常见说法。 */
    private fun cnToInt(s: String): Int? {
        if (s.contains("百")) return 100
        val shi = s.indexOf('十')
        if (shi >= 0) {
            val tens = if (shi == 0) 1 else CN_DIGIT[s[shi - 1]] ?: return null
            val ones = s.getOrNull(shi + 1)?.let { CN_DIGIT[it] } ?: 0
            return tens * 10 + ones
        }
        return if (s.length == 1) CN_DIGIT[s[0]] else null
    }

    /**
     * 常用口语比例/程度 → 百分比(0-100),整词匹配。必须在 firstNumber 之前判断:
     * - 「百分之五十」显式百分比:若先进 firstNumber,「百」会被 cnToInt 当成 100。
     * - 「一半」「三分之一」含中文数字字符,若先进 firstNumber 会被截成「一」=1、「三」=3 等错值。
     * 用于车窗开度与媒体音量。
     */
    private fun ratioPercent(t: String): Int? {
        PERCENT.find(t)?.groupValues?.get(1)?.let { s ->
            (s.toIntOrNull() ?: cnToInt(s))?.let { return it.coerceIn(0, 100) }
        }
        return when {
            t.contains("一半") || t.contains("二分之一") -> 50
            t.contains("大半") -> 70
            t.contains("小半") -> 30
            t.contains("三分之一") -> 33
            t.contains("三分之二") -> 67
            t.contains("四分之一") -> 25
            t.contains("四分之三") -> 75
            t.contains("全开") || t.contains("开满") || t.contains("全部打开") ||
                t.contains("完全打开") || t.contains("最大") -> 100
            t.contains("全关") || t.contains("关上") || t.contains("完全关") -> 0
            else -> null
        }
    }

    /**
     * 空调开关(set_climate_power):只处理「开/关空调」这类不带温度、不带程度词的纯开关意图。
     * 必须在 climate() 之前:带温度/程度(「空调调到22」「空调高一点」)交给 climate() 设温度,
     * 这里只在没数字、没高低冷热程度词时才命中,避免和设温度意图打架。
     */
    private fun climatePower(t: String): AgentReply? {
        if (!t.contains("空调")) return null
        if (firstNumber(t) != null) return null   // 带温度 → 设温度,不在这里处理
        // 带程度词(高/低/热/冷/暖/凉/最…)→ 走 climate() 设温度
        if (t.contains("高") || t.contains("低") || t.contains("热") || t.contains("冷") ||
            t.contains("暖") || t.contains("凉") || t.contains("最")) return null
        if (t.contains("关")) return reply("set_climate_power", "{\"on\":false}", "已关闭空调")
        if (t.contains("打开") || t.contains("开") || t.contains("启动") || t.contains("来"))
            return reply("set_climate_power", "{\"on\":true}", "已打开空调")
        return null
    }

    private fun climate(t: String): AgentReply? {
        if (!t.contains("空调") && !t.contains("温度")) return null
        val n = firstNumber(t)
        val temp = when {
            n != null -> n.coerceIn(16, 32)
            t.contains("最高") || t.contains("最热") -> 32
            t.contains("最低") || t.contains("最冷") -> 16
            t.contains("高") || t.contains("热") || t.contains("暖") -> 26
            t.contains("低") || t.contains("冷") || t.contains("凉") -> 22
            else -> return null
        }
        val result = "空调温度已设为 $temp 度"
        return reply("set_climate_temperature", "{\"temperature\":$temp}", result)
    }

    private fun seatHeating(t: String): AgentReply? {
        if (!t.contains("座椅") || !t.contains("加热")) return null
        val seat = if (t.contains("副驾")) "副驾" else "主驾"
        val level = when {
            t.contains("关") -> 0
            firstNumber(t) != null -> firstNumber(t)!!.coerceIn(0, 3)
            t.contains("最大") || t.contains("最高") || t.contains("高") -> 3
            t.contains("低") || t.contains("小") || t.contains("弱") -> 1
            else -> 2
        }
        val result = if (level == 0) "已关闭${seat}座椅加热" else "已开启${seat}座椅加热 $level 档"
        return reply("set_seat_heating", "{\"seat\":\"$seat\",\"level\":$level}", result)
    }

    private fun window(t: String): AgentReply? {
        if (!t.contains("窗")) return null
        val position = WINDOWS.firstOrNull { t.contains(it) } ?: "全部"
        val where = if (position == "全部") "所有车窗" else "${position}车窗"

        // 相对增减口语(「开大一点/降一点/关小些」):离线无状态镜像,给固定 20% 增量话术,
        // 不强行算绝对值。必须先于绝对值逻辑:否则「开大一点」无明确数字会被兜底成全开 100%。
        // 降=降玻璃=开大方向;升=升玻璃=关小方向。
        val relative = t.contains("一点") || t.contains("一些") || t.contains("点") || t.contains("些")
        if (relative && ratioPercent(t) == null && firstNumber(t) == null) {
            if (t.contains("开") || t.contains("大") || t.contains("多") || t.contains("降")) {
                return reply("control_window", "{\"position\":\"$position\",\"open_delta\":20}", "已将${where}开大 20%")
            }
            if (t.contains("关") || t.contains("小") || t.contains("少") || t.contains("升")) {
                return reply("control_window", "{\"position\":\"$position\",\"open_delta\":-20}", "已将${where}关小 20%")
            }
        }

        val opening = t.contains("开") || t.contains("降下") || t.contains("放下")
        val closing = t.contains("关") || t.contains("升上") || t.contains("升起")
        if (!opening && !closing) return null
        val percent = (ratioPercent(t) ?: firstNumber(t))?.coerceIn(0, 100)
            ?: if (closing) 0 else 100
        val action = if (percent == 0) "关闭" else "打开到 $percent%"
        val result = "已将$where$action"
        return reply("control_window", "{\"position\":\"$position\",\"open_percent\":$percent}", result)
    }

    private fun media(t: String): AgentReply? {
        // 暂停/关音乐:server 无独立「关媒体」工具,「关闭/关掉音乐」即暂停。
        // 收紧到「音乐/歌/媒体 + 关/停」,避免「关窗」「关空调」误入(它们已在前序分支拦截,这里双保险)。
        val mediaWord = t.contains("音乐") || t.contains("歌") || t.contains("媒体")
        if (t.contains("暂停") || t.contains("停止播放") || t.contains("别放了") ||
            (mediaWord && (t.contains("关") || t.contains("停")))) {
            return reply("media_pause", "{}", "已暂停播放")
        }
        if (t.contains("静音")) {
            return reply("set_media_volume", "{\"volume\":0}", "音量已调节到 0")
        }
        if (t.contains("音量") || t.contains("声音")) {
            // 相对增减口语(「开大一点/调高些」):离线无状态镜像,给固定增量话术,不强行算绝对值。
            // 必须先于绝对值分支:否则「大/高」会被当成绝对 60。
            val relative = t.contains("一点") || t.contains("一些") || t.contains("点") || t.contains("些")
            if (relative && (t.contains("大") || t.contains("高") || t.contains("增") || t.contains("升"))) {
                return reply("set_media_volume", "{\"delta\":4}", "声音增加了4")
            }
            if (relative && (t.contains("小") || t.contains("低") || t.contains("降") || t.contains("减"))) {
                return reply("set_media_volume", "{\"delta\":-4}", "声音减小了4")
            }
            val n = ratioPercent(t) ?: firstNumber(t) ?: when {
                t.contains("大") || t.contains("高") -> 60
                t.contains("小") || t.contains("低") -> 15
                else -> return null
            }
            val v = n.coerceIn(0, 100)
            return reply("set_media_volume", "{\"volume\":$v}", "音量已调节到 $v")
        }
        // 播放:解析具体曲目/歌手;未指定或泛指(音乐/歌/一首歌/随便)→ 随机播放。
        val m = Regex("(?:播放|放|来首|来一首|听)(.+)").find(t)
        if (m == null) {
            // 「播放」「放歌」「打开/开音乐」无具体曲目 → 随机播放;否则非播放意图,交还上层。
            val wantPlay = t.contains("播放") || t.contains("放歌") || t.contains("来首歌") ||
                ((t.contains("打开") || t.contains("开")) && mediaWord)
            return if (wantPlay)
                reply("media_play", "{\"random\":true}", "已为您随机播放") else null
        }
        val query = m.groupValues[1].trim().trimEnd('吧', '。', '，', '!', '！', '嘛', '啊', '呢')
        // 剥离泛指词(来一首/首/点/些/随便/随机/歌曲/歌/音乐)后若为空,说明没点具体曲目 → 随机播放。
        val core = query
            .replace(Regex("来?一?首"), "")
            .replace("随便", "").replace("随机", "")
            .replace("点", "").replace("些", "")
            .replace("歌曲", "").replace("歌", "")
            .replace("音乐", "").trim()
        if (core.isBlank()) {
            return reply("media_play", "{\"random\":true}", "已为您随机播放")
        }
        return reply("media_play", "{\"query\":\"$query\"}", "正在为您播放「$query」")
    }

    private fun findNearby(t: String): AgentReply? {
        if (t.contains("导航")) return null   // 含「导航」优先走 navigate
        val category = POI_CATEGORIES.firstOrNull { t.contains(it) } ?: return null
        val triggered = t.contains("附近") || t.contains("最近") || t.contains("周边") ||
            t.contains("找") || t.contains("查") || t.contains("哪里有") || t.contains("哪有")
        if (!triggered) return null
        val hits = POI_FAKE[category] ?: return null
        val result = "为您找到附近的$category：" + hits.joinToString("；")
        return reply("find_nearby", "{\"category\":\"$category\"}", result)
    }

    private fun navigate(t: String): AgentReply? {
        val m = Regex("(?:导航(?:到|去)?|带我去|去|到)(.+)").find(t) ?: return null
        val dest = m.groupValues[1].trim().trimEnd('吧', '。', '，', '!', '！')
        if (dest.isBlank()) return null
        return reply("navigate_to", "{\"destination\":\"$dest\"}", "已开始导航到「$dest」")
    }
}
