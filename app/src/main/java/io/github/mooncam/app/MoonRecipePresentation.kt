package io.github.mooncam.app

import android.content.Context
import androidx.core.os.ConfigurationCompat
import java.util.Locale

/** Present localized labels without mutating canonical catalog titles, prompts, category keys or IDs. */
internal object MoonRecipePresentation {
    private val WHITESPACE = Regex("\\s+")
    fun label(context: Context, key: String): String = stringId(key)?.let { context.getString(it) } ?: MoonI18n.tr(context, key)

    private fun language(context: Context) =
        ConfigurationCompat.getLocales(context.resources.configuration)[0]?.language

    fun isChinese(context: Context): Boolean = language(context) !in setOf("en", "fr", "ja")

    private val nativeTitleCache = mutableMapOf<String, Array<String>>()

    fun title(context: Context, preset: GradePreset, archive: MoonVisualArchive): String {
        val source = preset.recipe.title
        if (preset.custom) return source
        val entry = archive.find(preset.id)
        if (isChinese(context)) return source
        val locale = language(context)
        // Cloud-pack fr/ja titles (2026-12-29) beat the legacy slot arrays.
        val packTitle = when (locale) {
            "fr" -> entry?.preset?.titleFr?.takeIf(String::isNotBlank) ?: preset.titleFr.takeIf(String::isNotBlank)
            "ja" -> entry?.preset?.titleJa?.takeIf(String::isNotBlank) ?: preset.titleJa.takeIf(String::isNotBlank)
            else -> null
        }
        if (packTitle != null) return packTitle
        if (entry != null && (locale == "fr" || locale == "ja")) {
            val index = archiveIndex(preset.id)
            val titles = synchronized(nativeTitleCache) {
                nativeTitleCache.getOrPut(locale) { context.resources.getStringArray(R.array.moon_archive_local_titles) }
            }
            if (index != null) titles.getOrNull(index)?.takeIf(String::isNotBlank)?.let { return it }
        }
        // 爬取方案不在 archive 里、包内也无 english 字段：先认包内
        // englishTitle，再认代码内英文标题表，最后才回退中文原名。
        return entry?.englishTitle?.takeIf(String::isNotBlank)
            ?: preset.englishTitle.takeIf(String::isNotBlank)
            ?: MoonCrawlTitles.english(preset.id)
            ?: label(context, source)
    }

    /** PresetCategory 的本地化 label/hint（QA UI-02 分类 label 全中文）。 */
    fun categoryLabel(context: Context, category: PresetCategory): String =
        label(context, category.label)

    fun categoryHint(context: Context, category: PresetCategory): String =
        label(context, category.hint)

    /** One-line localized description from the cloud pack; prompt stays original. */
    fun summary(context: Context, preset: GradePreset): String? {
        if (preset.custom) return null
        val desc = when (MoonI18n.lang(context)) {
            "zh" -> preset.descZh; "fr" -> preset.descFr; "ja" -> preset.descJa; else -> preset.descEn
        }
        return desc.takeIf(String::isNotBlank)
    }

    fun promptDetail(context: Context, preset: GradePreset): String =
        summary(context, preset)?.let {
            it + "\n\n" + context.getString(R.string.moon_recipe_prompt_warning) + "\n" + preset.recipe.direction
        } ?: preset.recipe.direction

    /** The published id namespaces reserve fixed slots; don't use list order for translated titles. */
    private fun archiveIndex(id: String): Int? {
        val slot = id.substringAfterLast('-').toIntOrNull() ?: return null
        return (slot - 1).takeIf {
            (id.startsWith("ml-va-") && slot in 1..100) || (id.startsWith("ml-pt-") && slot in 101..200)
        }
    }

    fun search(context: Context, archive: MoonVisualArchive, preset: GradePreset,
               tab: String, tag: String, query: String): Boolean {
        if (query.isBlank()) return true
        val tags = archive.discoveryTags(preset, tab)
        val localized = (listOf(title(context, preset, archive)) + (tags + tab + tag).map { label(context, it) })
        val text = archive.discoverySearchText(preset, archive.find(preset), localized)
        return query.lowercase(Locale.ROOT).trim().split(WHITESPACE).all { it in text }
    }


    private fun stringId(key: String): Int? = when (key) {
        "我的提示词" -> R.string.moon_recipe_copy_001
        "全部" -> R.string.moon_recipe_copy_002
        "收藏" -> R.string.moon_recipe_copy_003
        "人物" -> R.string.moon_subject_person
        "美食" -> R.string.moon_subject_food
        "近景" -> R.string.moon_subject_close
        "远景" -> R.string.moon_subject_far
        "DIY发散" -> R.string.moon_subject_diy
        "人像写真" -> R.string.moon_scene_portrait
        "美食餐饮" -> R.string.moon_scene_food_scene
        "夜景城市" -> R.string.moon_scene_night
        "舞台演出" -> R.string.moon_scene_stage
        "旅行风光" -> R.string.moon_scene_travel
        "产品与静物" -> R.string.moon_scene_product
        "宠物" -> R.string.moon_scene_pet
        "节日庆典" -> R.string.moon_scene_festival
        "汽车与机能" -> R.string.moon_scene_car
        "双格" -> R.string.moon_scene_diptych
        "风格实验" -> R.string.moon_scene_experiment
        "街头与旅行" -> R.string.moon_scene_street
        "风光自然" -> R.string.moon_scene_landscape
        "建筑空间" -> R.string.moon_scene_architecture
        "儿童家庭" -> R.string.moon_scene_children
        "单人" -> R.string.moon_recipe_copy_007
        "群像" -> R.string.moon_recipe_copy_008
        "画质" -> R.string.moon_recipe_copy_009
        "调色" -> R.string.moon_recipe_copy_010
        "风格" -> R.string.moon_recipe_copy_011
        "艺术" -> R.string.moon_recipe_copy_012
        "艺术家" -> R.string.moon_recipe_copy_013
        "版式" -> R.string.moon_recipe_copy_014
        "海报" -> R.string.moon_recipe_copy_015
        "平面" -> R.string.moon_recipe_copy_016
        "未来影像" -> R.string.moon_recipe_copy_017
        "不限" -> R.string.moon_recipe_copy_018
        "所选方案" -> R.string.moon_recipe_copy_019
        "实体材料" -> R.string.moon_recipe_copy_020
        "实验出版" -> R.string.moon_recipe_copy_021
        "观念超现实" -> R.string.moon_recipe_copy_022
        "几何现代" -> R.string.moon_recipe_copy_023
        "版画印刷" -> R.string.moon_recipe_copy_024
        "地域民艺" -> R.string.moon_recipe_copy_025
        "现代绘画" -> R.string.moon_recipe_copy_026
        "电影海报" -> R.string.moon_recipe_copy_027
        "迷幻印刷" -> R.string.moon_recipe_copy_028
        "数字像素" -> R.string.moon_recipe_copy_029
        "唱片封面" -> R.string.moon_recipe_copy_030
        "暗调赛博" -> R.string.moon_recipe_copy_031
        "软性装饰" -> R.string.moon_recipe_copy_032
        "暗房胶片" -> R.string.moon_recipe_copy_033
        "实验排字" -> R.string.moon_recipe_copy_034
        "纪实电影" -> R.string.moon_recipe_copy_035
        "插画民艺" -> R.string.moon_recipe_copy_036
        "拼贴蒙太奇" -> R.string.moon_recipe_copy_037
        "观念广告" -> R.string.moon_recipe_copy_038
        "怪趣插画" -> R.string.moon_recipe_copy_039
        "像素摄影" -> R.string.moon_recipe_copy_040
        "手工版画" -> R.string.moon_recipe_copy_041
        "AI 方案" -> R.string.moon_recipe_copy_042
        "AI 冲洗" -> R.string.moon_recipe_copy_043
        "关闭 AI 方案" -> R.string.moon_recipe_copy_044
        "关闭 AI 冲洗" -> R.string.moon_recipe_copy_045
        "搜索方案" -> R.string.moon_recipe_copy_046
        "搜索名称、英文、标签或提示词" -> R.string.moon_recipe_copy_047
        "搜索方案或提示词" -> R.string.moon_recipe_copy_048
        "搜索方案名称或提示词" -> R.string.moon_recipe_copy_049
        "搜索当前分类的方案" -> R.string.moon_recipe_copy_050
        "方案分类" -> R.string.moon_recipe_copy_051
        "方案子分类" -> R.string.moon_recipe_copy_052
        "＋ 新建" -> R.string.moon_recipe_copy_053
        "导入或导出方案包" -> R.string.moon_recipe_copy_054
        "只选方案，不上传、不扣费" -> R.string.moon_recipe_copy_055
        "查看提示词" -> R.string.moon_recipe_copy_056
        "返回" -> R.string.moon_recipe_copy_057
        "使用方案" -> R.string.moon_recipe_copy_058
        "✓ 待使用" -> R.string.moon_recipe_copy_059
        "当前" -> R.string.moon_recipe_copy_060
        "★ 已收藏" -> R.string.moon_recipe_copy_061
        "还没有收藏 · 去分类里长按方案即可收藏" -> R.string.moon_recipe_copy_062
        "还没有保存的提示词" -> R.string.moon_recipe_copy_063
        "没有匹配方案" -> R.string.moon_recipe_copy_064
        "没有匹配的方案" -> R.string.moon_recipe_copy_065
        "没有找到匹配的方案" -> R.string.moon_recipe_copy_066
        "关闭" -> R.string.moon_recipe_copy_067
        "已选 · 未上传" -> R.string.moon_recipe_copy_068
        "已收藏" -> R.string.moon_recipe_copy_069
        "已取消收藏" -> R.string.moon_recipe_copy_070
        "下拉收回" -> R.string.moon_recipe_copy_071
        "上拉展开" -> R.string.moon_recipe_copy_072
        "收起 AI 方案" -> R.string.moon_recipe_copy_073
        "展开 AI 方案" -> R.string.moon_recipe_copy_074
        "待使用" -> R.string.moon_recipe_copy_075
        " · 自定义" -> R.string.moon_recipe_copy_076
        " · 效果示意" -> R.string.moon_recipe_copy_077
        " · 无参考图" -> R.string.moon_recipe_copy_078
        " · 待制图" -> R.string.moon_recipe_copy_079
        "导入" -> R.string.moon_recipe_copy_080
        "方案库" -> R.string.moon_recipe_copy_081
        "管理" -> R.string.moon_recipe_copy_082
        "点方案右侧的星标，收藏后会出现在这里" -> R.string.moon_recipe_copy_083
        "还没有自定义提示词" -> R.string.moon_recipe_copy_084
        "这个分类还没有方案" -> R.string.moon_recipe_copy_085
        "无法保存收藏，请重试" -> R.string.moon_recipe_copy_086
        "取消收藏：" -> R.string.moon_recipe_copy_087
        "收藏：" -> R.string.moon_recipe_copy_088
        "未收藏" -> R.string.moon_recipe_copy_089
        "方案详情" -> R.string.moon_recipe_copy_090
        "提示词" -> R.string.moon_recipe_copy_091
        "编辑／删除" -> R.string.moon_recipe_copy_092
        "复制为自定义" -> R.string.moon_recipe_copy_093
        "当前默认" -> R.string.moon_recipe_copy_094
        "设为默认" -> R.string.moon_recipe_copy_095
        "已选" -> R.string.moon_recipe_copy_096
        "未选" -> R.string.moon_recipe_copy_097
        "月" -> R.string.moon_recipe_copy_098
        "选冲洗方案" -> R.string.moon_recipe_copy_099
        "使用最初原片" -> R.string.moon_recipe_copy_100
        "使用当前滤镜版" -> R.string.moon_recipe_copy_101
        "使用当前成片" -> R.string.moon_recipe_copy_102
        "使用当前原片" -> R.string.moon_recipe_copy_103
        "还没有收藏，可切换分类。" -> R.string.moon_recipe_copy_104
        "看图推荐" -> R.string.moon_recipe_copy_105
        "返回选方案" -> R.string.moon_recipe_copy_106
        "另一次冲洗" -> R.string.moon_recipe_copy_107
        "确认生成新版本" -> R.string.moon_recipe_copy_108
        "确认发送照片副本" -> R.string.moon_recipe_copy_109
        "查看与重试" -> R.string.moon_recipe_copy_110
        "查看冲洗队列" -> R.string.moon_recipe_copy_111
        "导入成片" -> R.string.moon_recipe_copy_112
        "确认生成" -> R.string.moon_recipe_copy_113
        "选择外部应用" -> R.string.moon_recipe_copy_114
        "设置 AI 服务" -> R.string.moon_recipe_copy_115
        "返回选方案，可重新发送" -> R.string.moon_recipe_copy_116
        "上次冲洗已暂停，可查看原因后再重试。" -> R.string.moon_recipe_copy_117
        "照片原件不会改动，不需要重复提交。" -> R.string.moon_recipe_copy_118
        "这里只保存了冲洗草稿，无法确认照片已发送。已有成片可导入；没发出可返回选方案。" -> R.string.moon_recipe_copy_119
        "照片暂不可读，未发送。" -> R.string.moon_recipe_copy_120
        "确认后选择接收应用。发送不含定位信息的照片副本，在接收应用内启动生成。" -> R.string.moon_recipe_copy_121
        "没有可用的图生图服务，仍可浏览方案；不会发送照片。" -> R.string.moon_recipe_copy_122
        "没有有把握的推荐，可以直接选方案。" -> R.string.moon_recipe_copy_123
        "按本次用图推荐 · 缩略图为方案示意" -> R.string.moon_recipe_copy_124
        "本张照片的冲洗方案" -> R.string.moon_recipe_copy_125
        "本次 AI 冲洗" -> R.string.moon_recipe_copy_126
        "AI 自动冲洗方案" -> R.string.moon_recipe_copy_127
        "预选 AI 冲洗方案" -> R.string.moon_recipe_copy_128
        "选择要设置封面的配方" -> R.string.moon_recipe_copy_129
        "返回方案分类" -> R.string.moon_recipe_copy_130
        "全部方案" -> R.string.moon_recipe_copy_131
        "浏览全部冲洗方案" -> R.string.moon_recipe_copy_132
        "还没有收藏的方案" -> R.string.moon_recipe_copy_133
        "收藏方案" -> R.string.moon_recipe_copy_134
        "当前方案，" -> R.string.moon_recipe_copy_135
        "取消收藏 " -> R.string.moon_recipe_copy_136
        "收藏 " -> R.string.moon_recipe_copy_137
        "跟随相机影调" -> R.string.moon_recipe_copy_138
        "自然还原" -> R.string.moon_recipe_copy_139
        "清透日系胶片" -> R.string.moon_recipe_copy_140
        "夜场舞台" -> R.string.moon_recipe_copy_141
        "高反差黑白" -> R.string.moon_recipe_copy_142
        "晴蓝砂粉旅行插画" -> R.string.moon_recipe_copy_143
        "现代抽象几何" -> R.string.moon_recipe_copy_144
        "失焦九宫格" -> R.string.moon_recipe_copy_145
        "精灵化" -> R.string.moon_recipe_copy_146
        "构成主义 / 至上主义风格海报" -> R.string.moon_recipe_copy_147
        "夜景轻降噪" -> R.string.moon_recipe_copy_148
        "轻微虚焦修整" -> R.string.moon_recipe_copy_149
        "压缩痕迹清理" -> R.string.moon_recipe_copy_150
        "人像质感保全" -> R.string.moon_recipe_copy_151
        "月光放映室 · 冷幕暖肤" -> R.string.moon_recipe_copy_152
        "舞台 LED · 保蓝压紫" -> R.string.moon_recipe_copy_153
        "雨后城市 · 雾青灰" -> R.string.moon_recipe_copy_154
        "钨丝灯 · 暖夜" -> R.string.moon_recipe_copy_155
        "柔灰胶片 · 低饱和" -> R.string.moon_recipe_copy_156
        "稚拙手工招贴" -> R.string.moon_recipe_copy_157
        "错版孔版印刷" -> R.string.moon_recipe_copy_158
        "两色木刻" -> R.string.moon_recipe_copy_159
        "葛饰北斋 · 浮世绘线色" -> R.string.moon_recipe_copy_160
        "莫奈 · 反光与碎笔触" -> R.string.moon_recipe_copy_161
        "马蒂斯 · 剪纸形体" -> R.string.moon_recipe_copy_162
        "保罗·克利 · 线与色面" -> R.string.moon_recipe_copy_163
        "独立专辑封面 · 1:1 构图" -> R.string.moon_recipe_copy_164
        "胶片接触印样" -> R.string.moon_recipe_copy_165
        "暗房工艺" -> R.string.moon_recipe_copy_166
        "纪实影像" -> R.string.moon_recipe_copy_167
        "绘画版画" -> R.string.moon_recipe_copy_168
        "编辑数码" -> R.string.moon_recipe_copy_169
        "插画材质" -> R.string.moon_recipe_copy_170
        "封面设计" -> R.string.moon_recipe_copy_171
        "活动招贴" -> R.string.moon_recipe_copy_172
        "赛博朋克" -> R.string.moon_recipe_copy_173
        "黑色未来主义" -> R.string.moon_recipe_copy_174
        "工业未来" -> R.string.moon_recipe_copy_175
        "光学未来" -> R.string.moon_recipe_copy_176
        "软科幻" -> R.string.moon_recipe_copy_177
        "计算机织" -> R.string.moon_recipe_copy_178
        "数字建构主义" -> R.string.moon_recipe_copy_179
        "后互联网" -> R.string.moon_recipe_copy_180
        "霓虹巨城 · 赛博朋克" -> R.string.moon_recipe_copy_181
        "铬金属流行 · Y2K" -> R.string.moon_recipe_copy_182
        "黑色未来 · 巨构主义" -> R.string.moon_recipe_copy_183
        "机器视觉 · 工业未来" -> R.string.moon_recipe_copy_184
        "液态生物铬 · Y3K" -> R.string.moon_recipe_copy_185
        "光谱折射 · 光学未来" -> R.string.moon_recipe_copy_186
        "生态片场 · 软科幻" -> R.string.moon_recipe_copy_187
        "算法纺织 · 计算机织" -> R.string.moon_recipe_copy_188
        "数字建构主义海报" -> R.string.moon_recipe_copy_189
        "点阵印刷 · 后互联网" -> R.string.moon_recipe_copy_190
        "已有提示词草稿，请先保存或返回" -> R.string.moon_recipe_copy_191
        "这条提示词已不可用" -> R.string.moon_recipe_copy_192
        "已保存到「我的提示词」" -> R.string.moon_recipe_copy_193
        "查看" -> R.string.moon_recipe_copy_194
        "将创意方案用于自动冲洗？" -> R.string.moon_recipe_copy_195
        "取消" -> R.string.moon_recipe_copy_196
        "仅本张使用" -> R.string.moon_recipe_copy_197
        "编辑或删除" -> R.string.moon_recipe_copy_198
        "（副本）" -> R.string.moon_recipe_copy_199
        "名称（可选）" -> R.string.moon_recipe_copy_200
        "从剪贴板粘贴" -> R.string.moon_recipe_copy_201
        "提示词，例如：保留蓝紫舞台光，压低 LED 高光，肤色不要偏红。" -> R.string.moon_recipe_copy_202
        "保存到「我的提示词」。本机保存，不会生成、上传或切换当前方案。" -> R.string.moon_recipe_copy_203
        "粘贴后超过 6000 字，未修改草稿" -> R.string.moon_recipe_copy_204
        "编辑提示词" -> R.string.moon_recipe_copy_205
        "导入提示词" -> R.string.moon_recipe_copy_206
        "保存提示词" -> R.string.moon_recipe_copy_207
        "保存到本机" -> R.string.moon_recipe_copy_208
        "删除" -> R.string.moon_recipe_copy_209
        "放弃未保存的提示词？" -> R.string.moon_recipe_copy_210
        "继续编辑" -> R.string.moon_recipe_copy_211
        "放弃" -> R.string.moon_recipe_copy_212
        "这段提示词已保存" -> R.string.moon_recipe_copy_213
        "可以继续编辑，也可以离开草稿，查看已有方案。" -> R.string.moon_recipe_copy_214
        "查看已有方案" -> R.string.moon_recipe_copy_215
        "此名称已存在" -> R.string.moon_recipe_copy_216
        "这段提示词已存在，没有重复保存" -> R.string.moon_recipe_copy_217
        "无法写入本机方案，请重试" -> R.string.moon_recipe_copy_218
        "更新正在自动使用的方案？" -> R.string.moon_recipe_copy_219
        "保存会更新后续自动冲洗，不影响已排队的照片。" -> R.string.moon_recipe_copy_220
        "更新" -> R.string.moon_recipe_copy_221
        "无法设置默认方案，请重试" -> R.string.moon_recipe_copy_222
        "只删除本机方案，不删除照片，也不改变已经排队的调色。" -> R.string.moon_recipe_copy_223
        "无法删除方案" -> R.string.moon_recipe_copy_224
        " · ★ 已收藏" -> R.string.moon_recipe_copy_225
        "保存到「我的提示词」，本机保存，不会上传。保存后可直接设为默认。" -> R.string.moon_recipe_copy_226
        "先存着" -> R.string.moon_recipe_copy_227
        "再点保存即可另存为新条" -> R.string.moon_recipe_copy_228
        "刷新中…" -> R.string.moon_recipe_copy_229
        "刷新提示词库" -> R.string.moon_recipe_copy_230
        "参考图" -> R.string.moon_recipe_copy_231
        "双格模式" -> R.string.moon_recipe_copy_232
        "单格" -> R.string.moon_recipe_copy_233
        "另存为新条" -> R.string.moon_recipe_copy_234
        "已设为默认方案" -> R.string.moon_recipe_copy_235
        "当前分类里没有匹配方案，切到「全部」再搜一次" -> R.string.moon_recipe_copy_236
        "方案大类" -> R.string.moon_recipe_copy_237
        "查看已有" -> R.string.moon_recipe_copy_238
        "此名称已存在，换个名称或清空自动命名" -> R.string.moon_recipe_copy_239
        "现在就用它，还是先存着？" -> R.string.moon_recipe_copy_240
        "网络失败，继续用本地提示词库" -> R.string.moon_recipe_copy_241
        "这张已有冲洗任务，可再选其他方案排队；同方案不会重复提交。" -> R.string.moon_recipe_copy_242
        "这条双格提示词不支持单格切分，将按双格原样冲洗" -> R.string.moon_recipe_copy_243
        "这条方案暂时无法显示" -> R.string.moon_recipe_copy_244
        "画质优化" -> R.string.moon_recipe_copy_245
        "创意 · 风格化" -> R.string.moon_recipe_copy_246
        "创意 · 艺术家参考" -> R.string.moon_recipe_copy_247
        "创意 · 海报与拼贴" -> R.string.moon_recipe_copy_248
        "降噪、清晰度、细节恢复；尽量不改色彩和内容" -> R.string.moon_recipe_copy_249
        "只改色彩、光比和明暗；保留原有内容" -> R.string.moon_recipe_copy_250
        "按媒介或视觉风格重构照片" -> R.string.moon_recipe_copy_251
        "借鉴具名艺术家的用色、构图或笔触，不加签名" -> R.string.moon_recipe_copy_252
        "按版式重新组织主体、留白和元素" -> R.string.moon_recipe_copy_253
        "儿童" -> R.string.moon_recipe_copy_254
        "证件照与职业形象" -> R.string.moon_recipe_copy_255
        "产品广告" -> R.string.moon_recipe_copy_256
        "节日" -> R.string.moon_recipe_copy_257
        "封面海报" -> R.string.moon_recipe_copy_258
        "冲击风格" -> R.string.moon_recipe_copy_259
        "修复" -> R.string.moon_recipe_copy_260
        "待复核" -> R.string.moon_recipe_copy_261
        "海报与平面" -> R.string.moon_recipe_copy_262
        "未选默认方案" -> R.string.moon_recipe_copy_263
        "还没有收藏 · 点方案右侧星标或长按即可收藏" -> R.string.moon_recipe_copy_264
        "还没有保存的提示词 · 点「＋ 新建」添加" -> R.string.moon_recipe_copy_265
        "收藏的方案暂时不在库里（作者包未下载或方案已下架），开启作者或刷新提示词库后会回来" -> R.string.moon_recipe_copy_266
        "只搜当前分类；已关闭的分类和作者不会出现在「全部」里，可在设置里开启" -> R.string.moon_recipe_copy_267
        " · 参考图加载中" -> R.string.moon_recipe_copy_269
        "生成方式（不是场景分类）" -> R.string.moon_recipe_copy_270
        "保存后进「我的提示词」，不会进场景页签。这里决定生成模板：画质/调色只做保守修正，创意类可以重构画面。" -> R.string.moon_recipe_copy_271
        "保存进「我的提示词」；生成方式按「创意 · 风格化」处理" -> R.string.moon_recipe_copy_272
        "当前配方" -> R.string.moon_recipe_copy_273
        "未选默认方案 · 点一张设为当前" -> R.string.moon_recipe_copy_274
        "收藏或导入的提示词会优先显示在这里 · 点星标或长按可收藏" -> R.string.moon_recipe_copy_275
        "全部配方 › · 上滑展开，下滑收起" -> R.string.moon_recipe_copy_276
        "呈现方式" -> R.string.moon_recipe_copy_277
        "已选中" -> R.string.moon_recipe_copy_278
        "看额度" -> R.string.moon_recipe_copy_279
        "小工具" -> R.string.moon_recipe_copy_280
        "拍摄之外的小帮手" -> R.string.moon_recipe_copy_281
        "月光补光" -> R.string.moon_recipe_copy_282
        "屏幕变柔光灯 · 自拍补光" -> R.string.moon_recipe_copy_283
        "更多工具即将加入" -> R.string.moon_recipe_copy_284
        "关闭补光" -> R.string.moon_recipe_copy_285
        "色相" -> R.string.moon_recipe_copy_286
        "亮度" -> R.string.moon_recipe_copy_287
        "自定义色相" -> R.string.moon_recipe_copy_288
        "补光亮度" -> R.string.moon_recipe_copy_289
        "补光自拍快门" -> R.string.moon_recipe_copy_290
        "冷白" -> R.string.moon_recipe_copy_291
        "奶杏" -> R.string.moon_recipe_copy_292
        "蜜桃" -> R.string.moon_recipe_copy_293
        "雾蓝" -> R.string.moon_recipe_copy_294
        "落日" -> R.string.moon_recipe_copy_295
        "少女粉" -> R.string.moon_recipe_copy_296
        "薄荷" -> R.string.moon_recipe_copy_297
        "暖黄" -> R.string.moon_recipe_copy_298
        "选择要显示的冲洗分类，关掉的不再出现" -> R.string.moon_recipe_copy_300
        "双格提示词默认呈现" -> R.string.moon_recipe_copy_301
        "仅适用于双格照片的提示词：双格原样，或只取重构那一半做成单幅。单格方案不受影响" -> R.string.moon_recipe_copy_302
        "关掉不需要的分类，方案库和选方案时就不再出现，「全部」里也不会混进来。收藏和我的提示词不受影响，正在用的方案也不会被换掉。新分类默认开启；双格作者默认全部关闭，开启后才下载他的提示词包，不开不占流量和空间。" -> R.string.moon_recipe_copy_303
        "全部开启" -> R.string.moon_recipe_copy_304
        "恢复显示所有分类" -> R.string.moon_recipe_copy_305
        "一键全开或全关这一组" -> R.string.moon_recipe_copy_306
        "全开" -> R.string.moon_recipe_copy_307
        "全关" -> R.string.moon_recipe_copy_308
        "开启" -> R.string.moon_recipe_copy_309
        "至少保留一个分类，不然方案库就空了" -> R.string.moon_recipe_copy_311
        "清理作者包缓存" -> R.string.moon_recipe_copy_312
        "删掉已关闭作者下载的提示词包，再开需重新下载" -> R.string.moon_recipe_copy_313
        "随主包" -> R.string.moon_recipe_copy_314
        "已下载" -> R.string.moon_recipe_copy_315
        "下载中…" -> R.string.moon_recipe_copy_316
        "下载失败，点按重试" -> R.string.moon_recipe_copy_317
        "未下载，开启后下载" -> R.string.moon_recipe_copy_318
        "已开启，未下载，点按下载" -> R.string.moon_recipe_copy_319
        "待上线" -> R.string.moon_recipe_copy_320
        "这个作者的提示词包还没上线" -> R.string.moon_recipe_copy_321
        "下载失败，检查网络后重试" -> R.string.moon_recipe_copy_322
        "下载中，完成后自动出现；再点一次可关闭这个作者" -> R.string.moon_recipe_copy_323
        "整组" -> R.string.moon_recipe_copy_324
        "Moon 方案包" -> R.string.moon_recipe_copy_325
        "导入提示词文件" -> R.string.moon_recipe_copy_326
        "导出自定义方案 JSON" -> R.string.moon_recipe_copy_327
        "暂无可导出的自定义方案" -> R.string.moon_recipe_copy_328
        "没有新增方案" -> R.string.moon_recipe_copy_329
        "名称或提示词内容已存在，或自定义方案已达上限。现有方案未改动。" -> R.string.moon_recipe_copy_330
        "未导入提示词" -> R.string.moon_recipe_copy_331
        "方案库暂时不可用，现有方案未改动。" -> R.string.moon_recipe_copy_332
        "未导入方案包" -> R.string.moon_recipe_copy_333
        "无法在本机保存方案。" -> R.string.moon_recipe_copy_334
        "加入「我的提示词」。仅保存到本机，不会上传、生成或切换当前方案。生成方式按每条的分类处理，不是场景分类。" -> R.string.moon_recipe_copy_335
        "方案库没打开，方案数据没动。稍后再试，或在关于页发错误报告。" -> R.string.moon_recipe_copy_336
        "已关闭这个作者，下载完也不会出现" -> R.string.moon_recipe_copy_337
        else -> null
    }
}

internal fun Context.recipeCopy(key: String): String = MoonRecipePresentation.label(this, key)
internal fun Context.recipeTitle(preset: GradePreset, archive: MoonVisualArchive): String =
    MoonRecipePresentation.title(this, preset, archive)
