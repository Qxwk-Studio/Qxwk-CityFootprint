package top.qxwkstudio.travel.ui.achievements

import top.qxwkstudio.travel.ui.common.*

import android.os.Bundle
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import android.widget.LinearLayout
import android.widget.ProgressBar
import android.widget.TextView
import androidx.core.content.ContextCompat
import androidx.fragment.app.Fragment
import androidx.lifecycle.lifecycleScope
import kotlinx.coroutines.flow.collect
import kotlinx.coroutines.launch
import androidx.recyclerview.widget.LinearLayoutManager
import androidx.recyclerview.widget.RecyclerView
import androidx.viewpager2.widget.ViewPager2
import top.qxwkstudio.travel.R
import top.qxwkstudio.travel.data.SyncEvents
import top.qxwkstudio.travel.data.CheckinRepo
import top.qxwkstudio.travel.data.TripRepo
import top.qxwkstudio.travel.data.DataVersion
import top.qxwkstudio.travel.data.db.AchievementStateEntity
import top.qxwkstudio.travel.data.db.AppDatabase
import top.qxwkstudio.travel.databinding.FragmentAchievementsBinding
import top.qxwkstudio.travel.databinding.ItemAchievementBinding
import top.qxwkstudio.travel.logic.Achievements
import top.qxwkstudio.travel.logic.AchievementsEnglish
import top.qxwkstudio.travel.logic.Dates

/**
 * 成就页（2.0）：四个分类的滑动胶囊（占满整宽）+ ViewPager2 分页列表。
 *
 * 分类只有四个、没有「全部」：每个分类一页，胶囊平均分宽度。左右滑动是跟手翻页，
 * 相邻页常驻，拖动时两侧内容一起位移，滑块按 `position + positionOffset` 连续联动，
 * 松手按速度吸附；点胶囊则是平滑滚过去（跨两个分类也一路滑过去，不是直接跳）。
 *
 * 解锁进度卡是**列表第一项**，跟着列表一起滚 —— 之前钉在顶部，小屏上一滚就只剩它和两三张卡。
 * 每页各自保留滚动位置，翻回来不会跳回顶部。
 */
class AchievementsFragment : Fragment() {

    private var _binding: FragmentAchievementsBinding? = null
    private val binding get() = requireNotNull(_binding) { "binding 在视图生命周期外被访问" }

    private var states: Map<String, Achievements.State> = emptyMap()
    private var seenVersion = -1

    /** 已经创建出来的分类页（页面由 ViewPager2 持有，这里只为刷新数据时重铺）。 */
    private val pages = mutableMapOf<Int, RecyclerView>()

    /** 胶囊滑块与标签颜色的连续联动，见 [PagerSegments]。 */
    private lateinit var tracker: PagerSegments

    override fun onCreateView(inflater: LayoutInflater, container: ViewGroup?, savedInstanceState: Bundle?): View {
        _binding = FragmentAchievementsBinding.inflate(inflater, container, false)
        return binding.root
    }

    override fun onViewCreated(view: View, savedInstanceState: Bundle?) {
        super.onViewCreated(view, savedInstanceState)
        top.qxwkstudio.travel.ui.common.NavInset.apply(view)
        viewLifecycleOwner.lifecycleScope.launch {
            SyncEvents.events.collect { load() }
        }
        binding.root.fadeSlideIn()
        buildChips()
        tracker = PagerSegments(binding.segTrack, binding.chipIndicator, binding.chipContainer)
        binding.pager.adapter = PageAdapter()
        // 相邻分类提前铺好：拖动时是真内容在平移，而不是松手后才出现
        binding.pager.offscreenPageLimit = 1
        binding.pager.registerOnPageChangeCallback(object : ViewPager2.OnPageChangeCallback() {
            // 拖动、惯性、吸附都是同一条逐像素回调：滑块和标签色只在这一处更新
            override fun onPageScrolled(position: Int, positionOffset: Float, positionOffsetPixels: Int) {
                tracker.update(position + positionOffset)
            }
        })
        binding.pager.post { tracker.update(binding.pager.currentItem.toFloat()) }
    }

    override fun onHiddenChanged(hidden: Boolean) {
        super.onHiddenChanged(hidden)
        if (!hidden) {
            _binding?.root?.fadeSlideIn()
            load()
        }
    }

    override fun onResume() {
        super.onResume()
        if (seenVersion != DataVersion.current) load()
    }

    override fun onDestroyView() {
        pages.clear()
        _binding?.pager?.adapter = null
        _binding = null
        super.onDestroyView()
    }

    private fun load() {
        // 版本号在读库前取：读完再取的话，期间的写入会被「已是最新」吞掉
        val version = DataVersion.current
        viewLifecycleOwner.lifecycleScope.runIo({
            val db = AppDatabase.get(requireContext())
            val samples = CheckinRepo.listChronological(db).map {
                Achievements.Sample(it.cityName, it.checkinAt, it.rating)
            }
            val trips = TripRepo.list(db)
            val tripTimes = trips.map { it.startTime }
            val tripFacts = trips.map {
                Achievements.TripFacts(it.startTime, it.endTime, it.totalCostCents)
            }
            val evaluated = Achievements.evaluate(samples, tripTimes, tripFacts)

            val existing = db.achievements().list().associateBy { it.code }
            val rows = evaluated.map { (code, state) ->
                AchievementStateEntity(
                    code = code,
                    unlockedAt = existing[code]?.unlockedAt ?: state.unlockedAt,
                    progress = state.progress,
                    target = state.target,
                )
            }
            // 没变就不写：整表重写 89 行会连带触发 Room 失效通知与一次同步扫描，
            // 而这页每次 onResume / 同步事件都会重算一遍
            val changed = rows.filter { row ->
                val old = existing[row.code]
                old == null || old.unlockedAt != row.unlockedAt ||
                    old.progress != row.progress || old.target != row.target
            }
            if (changed.isNotEmpty()) db.achievements().upsertAll(changed)
            evaluated
        }) { result ->
            result.getOrNull()?.let {
                if (_binding == null) return@runIo
                states = it
                seenVersion = version
                val current = binding.pager.currentItem
                pages.forEach { (category, list) ->
                    val adapter = list.adapter as? AchievementAdapter ?: return@forEach
                    if (category == current) {
                        // 当前页先出内容，保证首帧就能看到进度
                        adapter.submit(rowsFor(category))
                    } else {
                        // 屏幕外页延到下一帧，避免首次进入时两页卡片一起 inflate 造成卡顿
                        list.post {
                            if (_binding == null || pages[category] !== list) return@post
                            adapter.submit(rowsFor(category))
                        }
                    }
                }
            }
        }
    }

    // ────────────────────────── 分类胶囊 ──────────────────────────

    private fun buildChips() {
        val container = binding.chipContainer
        container.removeAllViews()
        Achievements.categories.forEachIndexed { index, _ ->
            val chip = TextView(requireContext()).apply {
                text = categoryTitle(index)
                textSize = 12f
                gravity = android.view.Gravity.CENTER
                layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.MATCH_PARENT, 1f)
                // 初始颜色不在这里写：滑块和文字色只有一个来源（PagerSegments），否则两处会打架
                isClickable = true
                setOnClickListener { binding.pager.setCurrentItem(index, true) }
            }
            container.addView(chip)
        }
    }

    // ────────────────────────── 分页 ──────────────────────────

    /** 一个分类一页。每页自己的 ViewHolder 池（viewType = 页号），内容不会被别的分类复用。 */
    private inner class PageAdapter : RecyclerView.Adapter<PageHolder>() {
        override fun getItemCount(): Int = Achievements.categories.size

        override fun getItemViewType(position: Int): Int = position

        override fun onCreateViewHolder(parent: ViewGroup, viewType: Int): PageHolder {
            val ctx = parent.context
            val list = RecyclerView(ctx).apply {
                layoutManager = LinearLayoutManager(ctx)
                clipToPadding = false
                setPadding(dp(16), dp(12), dp(16), dp(16))
                adapter = AchievementAdapter()
                layoutParams = RecyclerView.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT,
                    ViewGroup.LayoutParams.MATCH_PARENT,
                )
                // 每页保留自己的滚动位置：翻回来不该跳回顶部
                setHasFixedSize(true)
            }
            pages[viewType] = list
            top.qxwkstudio.travel.ui.common.NavInset.apply(list)
            return PageHolder(list)
        }

        override fun onBindViewHolder(holder: PageHolder, position: Int) {
            (holder.list.adapter as AchievementAdapter).submit(rowsFor(position))
        }
    }

    private class PageHolder(val list: RecyclerView) : RecyclerView.ViewHolder(list)

    private fun isEnglish(): Boolean =
        resources.configuration.locales[0].language == "en"

    private fun categoryTitle(index: Int): String =
        if (isEnglish()) {
            AchievementsEnglish.categories.getOrElse(index) { Achievements.categories[index].title }
        } else {
            Achievements.categories[index].title
        }

    private fun localizedName(def: Achievements.AchievementDef): String =
        if (isEnglish()) AchievementsEnglish.name(def.code, def.name) else def.name

    private fun localizedDesc(def: Achievements.AchievementDef): String =
        if (isEnglish()) AchievementsEnglish.desc(def.code, def.desc) else def.desc

    private sealed interface Row {
        data class Header(val title: String, val done: Int, val total: Int) : Row
        data class Card(
            val category: Int,
            val def: Achievements.AchievementDef,
            val state: Achievements.State,
        ) : Row
    }

    private fun rowsFor(category: Int): List<Row> {
        val categories = Achievements.categories
        val codes = categories[category].items.map { it.code }
        val done = codes.count { states[it]?.done == true }
        val rows = ArrayList<Row>(codes.size + 1)
        rows.add(Row.Header(categoryTitle(category), done, codes.size))
        // 已完成的统一排到最上面；partition 是稳定分组，两组内部仍是原来的默认顺序
        val (completed, pending) = categories[category].items.partition { states[it.code]?.done == true }
        (completed + pending).forEach { def ->
            val state = states[def.code] ?: return@forEach
            rows.add(Row.Card(category, def, state))
        }
        return rows
    }

    private inner class AchievementAdapter : RecyclerView.Adapter<RecyclerView.ViewHolder>() {
        private var rows: List<Row> = emptyList()

        fun submit(newRows: List<Row>) {
            rows = newRows
            notifyDataSetChanged()
        }

        override fun getItemCount(): Int = rows.size

        override fun getItemViewType(position: Int): Int =
            if (rows[position] is Row.Header) TYPE_HEADER else TYPE_CARD

        override fun onCreateViewHolder(parent: ViewGroup, viewType: Int): RecyclerView.ViewHolder {
            val context = parent.context
            return if (viewType == TYPE_HEADER) {
                val card = LinearLayout(context).apply {
                    orientation = LinearLayout.VERTICAL
                    setBackgroundResource(R.drawable.bg_card)
                    setPadding(dp(14), dp(12), dp(14), dp(12))
                    layoutParams = RecyclerView.LayoutParams(
                        ViewGroup.LayoutParams.MATCH_PARENT,
                        ViewGroup.LayoutParams.WRAP_CONTENT,
                    ).apply { bottomMargin = dp(10) }
                }
                val titleRow = LinearLayout(context).apply {
                    orientation = LinearLayout.HORIZONTAL
                    gravity = android.view.Gravity.CENTER_VERTICAL
                }
                val title = TextView(context).apply {
                    textSize = 15f
                    setTypeface(typeface, android.graphics.Typeface.BOLD)
                    setTextColor(ContextCompat.getColor(context, R.color.fg))
                    layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f)
                }
                val percent = TextView(context).apply {
                    textSize = 12f
                    setTextColor(ContextCompat.getColor(context, R.color.text_secondary))
                }
                titleRow.addView(title)
                titleRow.addView(percent)
                card.addView(titleRow)

                val barRow = LinearLayout(context).apply {
                    orientation = LinearLayout.HORIZONTAL
                    gravity = android.view.Gravity.CENTER_VERTICAL
                    setPadding(0, dp(8), 0, 0)
                }
                val bar = ProgressBar(context, null, android.R.attr.progressBarStyleHorizontal).apply {
                    layoutParams = LinearLayout.LayoutParams(0, dp(6), 1f)
                    progressDrawable = ContextCompat.getDrawable(context, R.drawable.progress_rounded)
                }
                val barPercent = TextView(context).apply {
                    // 百分比按标题字号 + 主题色，作为这一行的强调数字
                    textSize = 15f
                    setTextColor(Palette.accent(context))
                    layoutParams = LinearLayout.LayoutParams(
                        ViewGroup.LayoutParams.WRAP_CONTENT,
                        ViewGroup.LayoutParams.WRAP_CONTENT,
                    ).apply { marginStart = dp(8) }
                }
                barRow.addView(bar)
                barRow.addView(barPercent)
                card.addView(barRow)
                HeaderHolder(card, title, percent, bar, barPercent)
            } else {
                val b = ItemAchievementBinding.inflate(LayoutInflater.from(context), parent, false)
                b.root.layoutParams = RecyclerView.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT,
                    ViewGroup.LayoutParams.WRAP_CONTENT,
                ).apply { bottomMargin = dp(10) }
                CardHolder(b)
            }
        }

        override fun onBindViewHolder(holder: RecyclerView.ViewHolder, position: Int) {
            when (val row = rows[position]) {
                is Row.Header -> {
                    val h = holder as HeaderHolder
                    h.title.text = row.title
                    h.percent.text = getString(R.string.ach_unlocked_count, row.done, row.total)
                    h.bar.max = row.total.coerceAtLeast(1)
                    h.bar.progress = row.done
                    h.barPercent.text = getString(
                        R.string.ach_category_percent,
                        row.done * 100 / row.total.coerceAtLeast(1),
                    )
                }
                is Row.Card -> bindCard(holder as CardHolder, row)
            }
        }

        private fun bindCard(holder: CardHolder, row: Row.Card) {
            val ctx = requireContext()
            val b = holder.binding
            val state = row.state
            b.root.alpha = if (state.done) 1f else 0.55f
            val milestone = when (val rule = row.def.rule) {
                is Achievements.Rule.CityCount -> rule.min
                is Achievements.Rule.CheckinCount -> rule.min
                is Achievements.Rule.TripCount -> rule.min
                else -> null
            }
            val iconRes = iconFor(row.def.code, row.category)
            if (row.category == 0 && milestone != null) {
                b.icon.visibility = View.GONE
                b.textMilestone.visibility = View.VISIBLE
                b.textMilestone.text = milestone.toString()
            } else {
                b.icon.visibility = View.VISIBLE
                b.textMilestone.visibility = View.GONE
                b.icon.setImageResource(iconRes)
            }
            b.textName.text = localizedName(row.def)
            b.textDesc.text = localizedDesc(row.def)

            if (state.done && state.unlockedAt != null) {
                b.textDate.visibility = View.VISIBLE
                b.textDate.text = getString(R.string.ach_unlocked_at, Dates.ymd(state.unlockedAt))
                b.checkBadge.visibility = View.VISIBLE
            } else {
                b.textDate.visibility = View.GONE
                b.checkBadge.visibility = View.GONE
            }

            b.bar.max = state.target.coerceAtLeast(1)
            b.bar.progress = state.progress
            b.textProgress.text = getString(R.string.ach_progress, state.progress, state.target)
            b.textProgress.setTextColor(
                if (state.done) Palette.accent(ctx)
                else ContextCompat.getColor(ctx, R.color.muted_fg),
            )
            b.root.isClickable = true
            b.root.isFocusable = true
            b.root.setOnClickListener {
                startActivity(
                    AchievementDetailActivity.intent(
                        context = ctx,
                        code = row.def.code,
                        done = state.done,
                        progress = state.progress,
                        target = state.target,
                        unlockedAt = state.unlockedAt ?: 0L,
                        milestone = milestone ?: 0,
                        iconRes = iconRes,
                    ),
                )
            }
        }
    }

    private class HeaderHolder(
        root: View,
        val title: TextView,
        val percent: TextView,
        val bar: ProgressBar,
        val barPercent: TextView,
    ) : RecyclerView.ViewHolder(root)

    private class CardHolder(val binding: ItemAchievementBinding) : RecyclerView.ViewHolder(binding.root)

    /** 逐条成就图标：按主题分组，允许同类共用，不再整类同一张图。 */
    private val achievementIcons = mapOf(
        // 足迹丰碑：反复去 / 花费 / 时长 / 评分
        "city_repeat_3" to R.drawable.ic_city,
        "city_repeat_5" to R.drawable.ic_city,
        "city_repeat_10" to R.drawable.ic_city,
        "city_repeat_20" to R.drawable.ic_city,
        "spend_1000" to R.drawable.ic_wallet,
        "spend_5000" to R.drawable.ic_wallet,
        "spend_10000" to R.drawable.ic_wallet,
        "days_3" to R.drawable.ic_calendar,
        "days_7" to R.drawable.ic_calendar,
        "days_10" to R.drawable.ic_calendar,
        "days_30" to R.drawable.ic_calendar,
        "rating_8" to R.drawable.ic_star,
        "rated_8_10" to R.drawable.ic_star,
        "rating_low_1" to R.drawable.ic_star_outline,
        "rated_low_10" to R.drawable.ic_star_outline,
        // 城市打卡
        "city_beijing" to R.drawable.ic_palace,
        "city_shijiazhuang" to R.drawable.ic_food,
        "city_handan" to R.drawable.ic_flag,
        "city_dalian" to R.drawable.ic_waves,
        "city_dandong" to R.drawable.ic_waves,
        "city_harbin" to R.drawable.ic_snow,
        "city_shanghai" to R.drawable.ic_city,
        "city_suzhou" to R.drawable.ic_palace,
        "city_xuzhou" to R.drawable.ic_flag,
        "city_hangzhou" to R.drawable.ic_waves,
        "city_huangshan" to R.drawable.ic_mountain,
        "city_xiamen" to R.drawable.ic_waves,
        "city_nanchang" to R.drawable.ic_palace,
        "city_jingdezhen" to R.drawable.ic_palette,
        "city_qingdao" to R.drawable.ic_waves,
        "city_weifang" to R.drawable.ic_wind,
        "city_luoyang" to R.drawable.ic_palace,
        "city_kaifeng" to R.drawable.ic_palace,
        "city_xinxiang" to R.drawable.ic_city,
        "city_wuhan" to R.drawable.ic_palace,
        "city_yichang" to R.drawable.ic_waves,
        "city_changsha" to R.drawable.ic_food,
        "city_zhangjiajie" to R.drawable.ic_mountain,
        "city_yueyang" to R.drawable.ic_palace,
        "city_chaozhou" to R.drawable.ic_food,
        "city_foshan" to R.drawable.ic_factory,
        "city_guilin" to R.drawable.ic_mountain,
        "city_liuzhou" to R.drawable.ic_food,
        "city_sanya" to R.drawable.ic_waves,
        "city_chongqing" to R.drawable.ic_mountain,
        "city_chengdu" to R.drawable.ic_food,
        "city_kunming" to R.drawable.ic_sun,
        "city_dali" to R.drawable.ic_mountain,
        "city_lijiang" to R.drawable.ic_palace,
        "city_lhasa" to R.drawable.ic_sun,
        "city_xian" to R.drawable.ic_palace,
        "city_yanan" to R.drawable.ic_redstar,
        "city_urumqi" to R.drawable.ic_food,
        "city_kashi" to R.drawable.ic_temple,
        // 巡游四方
        "coastal_city" to R.drawable.ic_waves,
        "special_zone" to R.drawable.ic_city,
        "grand_canal" to R.drawable.ic_waves,
        "jiangnan_all" to R.drawable.ic_waves,
        "great_wall" to R.drawable.ic_wall,
        "silk_road" to R.drawable.ic_compass,
        "space_launch" to R.drawable.ic_rocket,
        "island_city" to R.drawable.ic_waves,
        "plateau_city" to R.drawable.ic_mountain,
        "metro_all" to R.drawable.ic_city,
        "municipality_all" to R.drawable.ic_city,
        "prov_capitals_all" to R.drawable.ic_palace,
        "hk_macau" to R.drawable.ic_city,
        "ancient_capitals" to R.drawable.ic_palace,
        "shanhe_four" to R.drawable.ic_palace,
        "northeast_all" to R.drawable.ic_snow,
        "five_mountains" to R.drawable.ic_mountain,
        "four_grottoes" to R.drawable.ic_temple,
        "buddhist_mountains" to R.drawable.ic_temple,
        "red_sites" to R.drawable.ic_redstar,
        "rehe_province" to R.drawable.ic_tree,
        // 极限挑战
        "east_end_jiamusi" to R.drawable.ic_compass,
        "south_end_sansha" to R.drawable.ic_compass,
        "west_end_kezilesu" to R.drawable.ic_compass,
        "north_end_daxinganling" to R.drawable.ic_compass,
        "arid_turpan" to R.drawable.ic_desert,
        "rainiest_yaan" to R.drawable.ic_rain,
        "sunny_baotou" to R.drawable.ic_sun,
        "hottest_turpan" to R.drawable.ic_sun,
        "coldest_hulunbuir" to R.drawable.ic_snow,
        "highest_naqu" to R.drawable.ic_mountain,
        "lowest_turpan" to R.drawable.ic_mountain,
        "windy_alashankou" to R.drawable.ic_wind,
        "dusty_akesu" to R.drawable.ic_desert,
    )

    private fun iconFor(code: String, category: Int): Int =
        achievementIcons[code] ?: iconFor(category)

    private fun iconFor(category: Int): Int = when (category) {
        0 -> R.drawable.ic_achievement
        1 -> R.drawable.ic_stamp
        2 -> R.drawable.ic_compass
        else -> R.drawable.ic_peak
    }

    private fun dp(value: Int): Int = (value * resources.displayMetrics.density).toInt()

    private companion object {
        const val TYPE_HEADER = 0
        const val TYPE_CARD = 1
    }
}
