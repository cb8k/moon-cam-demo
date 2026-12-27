package io.github.mooncam.app

import android.content.Context

/**
 * Browsing metadata only. Recipe IDs, prompts, request parameters and saved history are unchanged.
 * Groups follow what the source photo is, per Otto's 2026-12-16 taxonomy:
 * 人物 / 美食 / 近景 / 远景 / DIY发散 (creative reconstruction of any subject).
 */
internal object MoonRecipeSubjects {
    const val personalTab = "我的提示词"
    private const val KEY_DISABLED_GROUPS = "moon_disabled_recipe_groups"
    private const val KEY_AUTHOR_CHOICES = "moon_author_choices"
    val builtinGroups = listOf("人物", "美食", "近景", "远景", "DIY发散")

    /**
     * 分类 tab 动态生成：读云端提示词包 subjects 里实际出现的分组名，
     * 按包内 subject_order 排序（没给顺序的排后面、按名称），新分类
     * 随包更新自动出现，不用发版。无云端包（离线且无缓存）回退内置五组。
     */
    // 卡顿专项（1.5.26）：groups 此前每次访问都 flatten 全部 subjects
    // （800 条）建集合+排序，而 browse 逐条 `tab in groups` 触发——打开
    // 配方库等于 800 次整表 flatten，主线程卡顿主因。按
    // (云端包实例, 作者包指纹) 缓存，包刷新/作者开关变化自动失效。
    @Volatile private var groupsCacheKey: String? = null
    @Volatile private var groupsCache: List<String>? = null

    val groups: List<String>
        get() {
            val pack = MoonPromptPack.currentOrNull() ?: return builtinGroups
            val key = "${System.identityHashCode(pack)}|${MoonAuthorPacks.loadedStamp()}"
            groupsCache?.takeIf { groupsCacheKey == key }?.let { return it }
            // 已下载载入的作者包 subjects 并入；未开启/未下载的作者代码不在场，
            // 选择面板与方案库不会出现空作者 tab。
            val present = MoonAuthorPacks.mergedSubjects(pack.subjects)
                .values.flatten().toSet()
            val result = if (present.isEmpty()) builtinGroups else {
                val ordered = pack.subjectOrder.filter { it in present }
                val rest = (present - ordered.toSet()).sorted()
                (ordered + rest).ifEmpty { builtinGroups }
            }
            groupsCacheKey = key; groupsCache = result
            return result
        }

    /**
     * 分类开关（Otto 2026-12-22：设置里可关掉不需要的分类）。
     * 存「已关闭」集合而不是「已开启」：提示词包更新带来的新分类默认开启，
     * 不会因为旧设置被误藏。关闭只影响浏览入口（分类 tab、「全部」、
     * 看图推荐），收藏、我的提示词与当前正在用的方案不受影响。
     */
    @Volatile private var disabledGroups: Set<String> = emptySet()

    /**
     * 双格作者开关（Otto 2026-12-23）：逐个作者独立开关，手动选择单独存
     * 「CODE=1/0」，包更新不覆盖。默认：三位作者（VAE/XQB/XXD）全部关（Otto 2026-12-27），
     * 用户在设置手动开启后才显示/下载；已手动开启过的用户保持开启。
     */
    @Volatile private var authorChoices: Map<String, Boolean> = emptyMap()

    fun load(context: Context) {
        val prefs = context.getSharedPreferences(
            MoonUpgradeCompat.CAMERA_PREFS, Context.MODE_PRIVATE)
        disabledGroups = runCatching {
            prefs.getStringSet(KEY_DISABLED_GROUPS, emptySet()).orEmpty().toSet()
        }.getOrDefault(emptySet())
        authorChoices = runCatching {
            prefs.getStringSet(KEY_AUTHOR_CHOICES, emptySet()).orEmpty()
                .mapNotNull { entry ->
                    val code = entry.substringBefore('=')
                    val value = entry.substringAfter('=', "")
                    if (isAuthorCode(code) && value in listOf("0", "1"))
                        code to (value == "1") else null
                }.toMap()
        }.getOrDefault(emptyMap())
    }

    private fun enabledWith(group: String, disabled: Set<String>,
                            choices: Map<String, Boolean>): Boolean =
        if (isAuthorCode(group)) {
            choices[group] ?: false
        } else group !in disabled

    fun isGroupEnabled(group: String): Boolean =
        enabledWith(group, disabledGroups, authorChoices)

    /** 当前包里实际存在且已开启的细分类。 */
    val enabledGroups: List<String> get() = groups.filter(::isGroupEnabled)

    /**
     * 开/关一组细分类。至少保留一个开启的分类，否则方案库只剩空壳；
     * 会关到全空时返回 false 且不落盘，由设置页提示。
     */
    fun setGroupsEnabled(context: Context, targets: Collection<String>, enabled: Boolean): Boolean {
        val authors = targets.filter(::isAuthorCode)
        val others = targets.filterNot(::isAuthorCode)
        val nextDisabled = (if (enabled) disabledGroups - others.toSet()
            else disabledGroups + others) - authors.toSet()
        val nextChoices = authorChoices + authors.associateWith { enabled }
        // 至少保留一个开启的在场分类（未下载作者不算在场，防方案库空壳）。
        if (groups.none { enabledWith(it, nextDisabled, nextChoices) }) return false
        disabledGroups = nextDisabled
        authorChoices = nextChoices
        context.getSharedPreferences(MoonUpgradeCompat.CAMERA_PREFS, Context.MODE_PRIVATE)
            .edit()
            .putStringSet(KEY_DISABLED_GROUPS, nextDisabled)
            .putStringSet(KEY_AUTHOR_CHOICES,
                nextChoices.map { (code, on) -> "$code=${if (on) 1 else 0}" }.toSet())
            .apply()
        return true
    }

    fun setGroupEnabled(context: Context, group: String, enabled: Boolean): Boolean =
        setGroupsEnabled(context, listOf(group), enabled)

    /**
     * 全部重新开启：普通分类清掉关闭记录（新分类仍默认开启）；
     * 作者全部记为手动开启（下载由设置页触发，未上线的作者包开不了）。
     */
    fun enableAllGroups(context: Context) {
        disabledGroups = emptySet()
        authorChoices = MoonAuthorPacks.catalog()
            .filter { it.available }.associate { it.code to true }
        context.getSharedPreferences(MoonUpgradeCompat.CAMERA_PREFS, Context.MODE_PRIVATE)
            .edit().remove(KEY_DISABLED_GROUPS)
            .putStringSet(KEY_AUTHOR_CHOICES,
                authorChoices.map { (code, on) -> "$code=${if (on) 1 else 0}" }.toSet())
            .apply()
    }

    /** 条目所属作者代码（无作者归属返回空）。 */
    fun authorsOf(id: String): List<String> {
        val pack = MoonPromptPack.currentOrNull() ?: return emptyList()
        return MoonAuthorPacks.mergedSubjects(pack.subjects)[id]
            .orEmpty().filter(::isAuthorCode)
    }

    /**
     * 作者门：关掉某作者后其条目不出现在选择/库/全部（收藏/我的/当前
     * 不走这里，不受影响）。无作者归属的条目照常。
     */
    fun authorVisible(id: String): Boolean {
        val authors = authorsOf(id)
        return authors.isEmpty() || authors.any(::isGroupEnabled)
    }

    /**
     * 「全部」里是否露面：只属于已关闭分类的方案不混进来；
     * 同时属于某个开启分类的照常出现；归属不明的（无分类映射）保留，
     * 免得关一个分类误伤没标注的方案。没关任何分类时全露面。
     */
    fun visibleInAll(id: String): Boolean {
        if (!authorVisible(id)) return false
        if (disabledGroups.isEmpty()) return true
        // 作者条目只认作者开关：「双格」行关掉只收起全部 chip，
        // 已开启作者的条目在「全部」里照常出现。
        if (authorsOf(id).isNotEmpty()) return true
        val mine = groups.filter { supports(id, it) }
        return mine.isEmpty() || mine.any(::isGroupEnabled)
    }

    fun browseTabs() = listOf(personalTab, "全部", "收藏") + enabledGroups

    /**
     * 二级分类（Otto 2026-12-21：类型过多平铺太长）。
     * 一级大类 -> 二级细分类（即云端包 subject_order 的分组名）。
     * 纯 App 端映射归组，不动云端包结构，旧版 App 不受影响；
     * 包里新增的未知分组自动落「风格实验」，不会消失。
     */
    val topGroups: List<Pair<String, List<String>>> = listOf(
        "人像" to listOf("人物", "证件照与职业形象", "儿童"),
        "场景" to listOf("美食", "近景", "远景", "建筑空间", "宠物"),
        "海报平面" to listOf("封面海报", "产品广告", "节日"),
        "双格" to listOf("双格"),
        "风格实验" to listOf("DIY发散", "冲击风格", "修复")
    )

    /**
     * 双格作者代码（Otto 2026-12-23：三个人按拼音首字母/英文名前 3 位分类，
     * 如 Vaeen Ai Design -> VAE）。导入侧在 pack subjects 里给每条双格加
     * 三字母大写代码分组（与「双格」并列）；App 侧动态认领为双格二级，
     * 不落「风格实验」未知分组。validGroupName 对三字母代码无碍（1..16 长）。
     */
    private val authorCodeRegex = Regex("^[A-Z]{3}$")
    fun isAuthorCode(group: String): Boolean = authorCodeRegex.matches(group)

    /** 一级 tab 全表：我的/全部/收藏为特殊一级（无二级），其后为大类。 */
    fun topTabs(): List<String> = listOf(personalTab, "全部", "收藏") + topGroups.map { it.first }

    /** 某一级下的全部二级细分类（含已关闭，设置页开关列表用）；特殊一级返回空。 */
    fun allChildrenOf(top: String): List<String> {
        val present = groups.toSet()
        val known = topGroups.flatMap { it.second }.toSet()
        val mapped = topGroups.firstOrNull { it.first == top }?.second.orEmpty()
        val children = mapped.filter { it in present }.toMutableList()
        // 双格二级：作者目录全列（设置页逐个开关，未下载也列）；
        // 浏览侧 childrenOf 再按开启+已载入过滤，不出现空作者。
        if (top == "双格") children += MoonAuthorPacks.catalog().map { it.code }
        if (top == "风格实验") children += (present - known)
            .filterNot(::isAuthorCode).sorted()
        return children
    }

    /**
     * 某一级下已开启的二级细分类（浏览入口用）；特殊一级返回空。
     * 作者代码还须已下载载入（VAE 随主包恒载入），全关/未下载时
     * 双格大类随之不出现，不留空分类。
     */
    fun childrenOf(top: String): List<String> = allChildrenOf(top).filter { child ->
        isGroupEnabled(child) && (!isAuthorCode(child) || MoonAuthorPacks.isLoaded(child))
    }

    /** 细分类所属一级；特殊 tab 返回自身，作者代码归「双格」，未知分组落「风格实验」。 */
    fun topOf(tab: String): String {
        if (tab == personalTab || tab == "全部" || tab == "收藏") return tab
        if (isAuthorCode(tab)) return "双格"
        return topGroups.firstOrNull { tab in it.second }?.first ?: "风格实验"
    }

    private const val PERSON = 1
    private const val FOOD = 2
    private const val CLOSE = 4
    private const val FAR = 8
    private const val DIY = 16
    private const val ALL_SUBJECTS = PERSON or FOOD or CLOSE or FAR

    private val routes = mutableMapOf<String, Int>().apply {
        fun add(mask: Int, vararg ids: String) = ids.forEach { id -> put(id, mask) }
        fun va(mask: Int, vararg ids: Int) =
            ids.forEach { i -> put("ml-va-" + i.toString().padStart(4, '0'), mask or DIY) }

        // Visual archive (poster/graphic): every entry is a creative reconstruction (DIY发散);
        // the subject bits say which source photos it suits.
        va(PERSON, 5, 15, 16, 18, 20, 21, 25, 27, 33, 38, 39, 40, 46, 55, 59, 67,
            68, 69, 70, 71, 75, 78, 79, 80, 81, 82, 83, 85, 87, 98, 99)
        va(FAR, 9, 26, 30, 52, 56, 63, 90, 94)
        va(CLOSE, 2, 4, 6, 10, 17, 48, 53, 60, 61, 65, 66, 73, 84, 91, 97)
        va(PERSON or CLOSE or FAR, 1, 3, 7, 8, 13, 19, 23, 28, 32, 34, 35, 36, 37,
            50, 51, 64, 72, 74, 93, 96, 100)
        // Future-imaging set.
        // Future-imaging set, rewritten 2026-12-16 into concrete usable scenes.
        add(FAR or PERSON or DIY, "ml-fx-0021", "ml-fx-0027")          // 未来城市街景 / 轨道站台
        add(PERSON or DIY, "ml-fx-0022", "ml-fx-0028", "ml-fx-0030")    // 赛博人像 / 机能穿搭 / 全息合影
        add(CLOSE or FAR or DIY, "ml-fx-0023")                          // 智能家居一角
        add(CLOSE or DIY, "ml-fx-0024")                                 // 概念产品台
        add(PERSON or FAR or DIY, "ml-fx-0025")                         // 山海经异兽同框
        add(FAR or CLOSE or DIY, "ml-fx-0026")                          // 山海经异植
        add(FOOD or CLOSE or DIY, "ml-fx-0029")                         // 未来夜市摊位

        // Practical built-ins, by subject.
        add(PERSON, "quality_skin", "color_moonlight", "color_stage_led", "stage",
            "person_group", "person_backlight", "person_figurine_desk", "person_90s_film_still",
        "person_professional_headshot", "person_christmas_seasonal", "person_outfit_swap",
        "far_landmark_portrait")
        add(FOOD, "food_warm", "food_clean", "food_dark", "food_street")
        add(CLOSE, "close_macro", "close_product", "close_flower")
        add(FAR, "far_city", "far_mountain", "far_sea", "color_rain", "artist_monet",
            "creative_travel_ink")
        add(FAR or CLOSE, "quality_night_noise")
        add(CLOSE or DIY, "creative_defocus_grid")
        // Trending set merged 2026-12-16 (1.3.3).
        add(PERSON or DIY, "person_figurine_desk")
        add(PERSON, "person_90s_film_still", "person_professional_headshot",
            "person_christmas_seasonal", "person_outfit_swap")
        add(FOOD or DIY, "food_dish_poster", "food_ingredient_poster")
        add(CLOSE, "close_white_background")
        add(CLOSE or DIY, "close_miniature_world", "creative_animal_worker")
        add(FAR or DIY, "far_giant_object_city", "far_qinglv_mountains")
        add(PERSON or FAR, "far_landmark_portrait")
        add(ALL_SUBJECTS or DIY, "creative_watercolor_redraw", "creative_social_cover")
        add(ALL_SUBJECTS, "camera_look", "natural", "film", "mono", "quality_motion",
            "quality_clean", "color_tungsten", "color_film_muted")
        add(ALL_SUBJECTS or DIY, "style_naive", "style_riso", "style_woodcut",
            "artist_hokusai", "artist_matisse", "artist_klee", "layout_album",
            "layout_contact", "creative_abstract_geometry", "creative_neon_spirit",
            "creative_constructivism")
    }.toMap()

    // Portrait archive ranges: darkroom/documentary stay photo-faithful (人物 only);
    // painting/print/folk/experimental/digital/material/surreal are also DIY发散.
    /** 云端 subjects 映射优先（id -> 分组名）；包里没有该 id 时回退内置 routes。 */
    private fun cloudMask(id: String): Int {
        val groups = MoonPromptPack.currentOrNull()?.subjects?.get(id) ?: return 0
        var mask = 0
        for (group in groups) {
            mask = mask or when (group) {
                "人物" -> PERSON; "美食" -> FOOD; "近景" -> CLOSE; "远景" -> FAR; "DIY发散" -> DIY
                else -> 0
            }
        }
        return mask
    }

    private fun mask(id: String): Int {
        cloudMask(id).takeIf { it != 0 }?.let { return it }
        routes[id]?.let { return it }
        if (id.startsWith("ml-pt-")) {
            val n = id.removePrefix("ml-pt-").toIntOrNull() ?: return PERSON
            return if (n in 101..120) PERSON else PERSON or DIY
        }
        if (id.startsWith("ml-va-") || id.startsWith("ml-fx-")) return DIY
        return 0
    }

    fun supports(id: String, group: String): Boolean {
        // 云端新分类（证件照/宠物/修复等）只在 subjects 里有，内置 routes 没有：
        // 先查云端映射命中，再回退内置五组的 mask。
        val pack = MoonPromptPack.currentOrNull()
        if (pack != null &&
            MoonAuthorPacks.mergedSubjects(pack.subjects)[id]?.contains(group) == true) return true
        val bit = when (group) {
            "人物" -> PERSON; "美食" -> FOOD; "近景" -> CLOSE; "远景" -> FAR; "DIY发散" -> DIY
            else -> 0
        }
        return mask(id) and bit != 0
    }

    private val synonyms = mapOf(
        "人物" to listOf("人像", "肖像", "自拍", "合影", "portrait"),
        "美食" to listOf("食物", "餐桌", "料理", "咖啡", "蛋糕", "food"),
        "近景" to listOf("特写", "微距", "静物", "产品", "花草", "macro"),
        "远景" to listOf("风景", "城市", "旅行", "山海", "天际线", "landscape"),
        "DIY发散" to listOf("创意", "发散", "海报", "拼贴", "抽象", "diy")
    )

    fun searchTerms(id: String): List<String> = groups.filter { supports(id, it) }
        .flatMap { listOf(it) + synonyms[it].orEmpty() + subjectTags(id, it) }

    /** Practical subject presets first, then the most subject-specific entries. */
    fun specificity(id: String): Int {
        val practical = if (id.startsWith("food_") || id.startsWith("close_") ||
            id.startsWith("far_") || id.startsWith("person_")) 0 else 10
        return practical + Integer.bitCount(mask(id))
    }

    private val singlePortrait = setOf("ml-va-0015", "ml-va-0018", "ml-va-0071", "ml-fx-0030",
        "quality_skin", "color_moonlight", "natural", "mono", "color_stage_led", "stage",
        "person_backlight")
    private val groupPortrait = setOf("ml-va-0038", "ml-va-0040", "ml-va-0081", "ml-va-0087",
        "ml-pt-0111", "ml-pt-0112", "ml-pt-0113", "ml-pt-0116", "ml-pt-0118", "ml-pt-0120",
        "color_stage_led", "stage", "natural", "quality_skin", "mono", "person_group")

    fun subjectTags(id: String, group: String): List<String> =
        if (group != "人物" || !supports(id, group)) emptyList()
        else buildList {
            if (id.startsWith("ml-pt-") || id in singlePortrait) add("单人")
            if (id in groupPortrait) add("群像")
        }
}
