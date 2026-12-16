package io.github.mooncam.app

import android.content.Context
import androidx.core.os.ConfigurationCompat
import java.util.Locale

/** Present localized labels without mutating canonical catalog titles, prompts, category keys or IDs. */
internal object MoonRecipePresentation {
    fun label(context: Context, key: String): String = stringId(key)?.let { context.getString(it) } ?: key

    private fun language(context: Context) =
        ConfigurationCompat.getLocales(context.resources.configuration)[0]?.language

    fun isChinese(context: Context): Boolean = language(context) !in setOf("en", "fr", "ja")

    private val nativeTitleCache = mutableMapOf<String, Array<String>>()

    fun title(context: Context, preset: GradePreset, archive: MoonVisualArchive): String {
        val source = preset.recipe.title
        if (preset.custom) return source
        val entry = archive.find(preset.id)
        if (entry != null) futureTitles[preset.id]?.let { return label(context, it) }
        if (isChinese(context)) return source
        val locale = language(context)
        if (entry != null && (locale == "fr" || locale == "ja")) {
            val index = archiveIndex(preset.id)
            val titles = synchronized(nativeTitleCache) {
                nativeTitleCache.getOrPut(locale) { context.resources.getStringArray(R.array.moon_archive_local_titles) }
            }
            if (index != null) titles.getOrNull(index)?.takeIf(String::isNotBlank)?.let { return it }
        }
        return entry?.englishTitle?.takeIf(String::isNotBlank) ?: label(context, source)
    }

    /** Localized editorial copy only. The actual recipe and user-entered prompt stay unchanged. */
    fun summary(context: Context, preset: GradePreset): String? {
        if (preset.custom) return null
        val id = when (preset.id) {
            "ml-fx-0021" -> R.string.moon_future_summary_21
            "ml-fx-0022" -> R.string.moon_future_summary_22
            "ml-fx-0023" -> R.string.moon_future_summary_23
            "ml-fx-0024" -> R.string.moon_future_summary_24
            "ml-fx-0025" -> R.string.moon_future_summary_25
            "ml-fx-0026" -> R.string.moon_future_summary_26
            "ml-fx-0027" -> R.string.moon_future_summary_27
            "ml-fx-0028" -> R.string.moon_future_summary_28
            "ml-fx-0029" -> R.string.moon_future_summary_29
            "ml-fx-0030" -> R.string.moon_future_summary_30
            else -> return null
        }
        return context.getString(id)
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
        return query.lowercase(Locale.ROOT).trim().split(Regex("\\s+")).all { it in text }
    }

    private val futureTitles = mapOf(
        "ml-fx-0021" to "未来城市街景 · 雨夜霓虹",
        "ml-fx-0022" to "赛博人像 · 街头霓虹",
        "ml-fx-0023" to "未来日常 · 智能家居一角",
        "ml-fx-0024" to "未来物件 · 概念产品台",
        "ml-fx-0025" to "山海经实拍 · 异兽同框",
        "ml-fx-0026" to "山海经实拍 · 山野异植",
        "ml-fx-0027" to "未来旅行 · 轨道站台",
        "ml-fx-0028" to "未来穿搭 · 日常机能风",
        "ml-fx-0029" to "未来市集 · 夜市摊位",
        "ml-fx-0030" to "未来合影 · 全息相框"
    )

    private fun stringId(key: String): Int? = when (key) {
        "我的提示词" -> R.string.moon_recipe_copy_001
        "全部" -> R.string.moon_recipe_copy_002
        "收藏" -> R.string.moon_recipe_copy_003
        "人物" -> R.string.moon_subject_person
        "美食" -> R.string.moon_subject_food
        "近景" -> R.string.moon_subject_close
        "远景" -> R.string.moon_subject_far
        "DIY发散" -> R.string.moon_subject_diy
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
        else -> null
    }
}

internal fun Context.recipeCopy(key: String): String = MoonRecipePresentation.label(this, key)
internal fun Context.recipeTitle(preset: GradePreset, archive: MoonVisualArchive): String =
    MoonRecipePresentation.title(this, preset, archive)
