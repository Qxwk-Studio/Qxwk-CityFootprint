package top.qxwkstudio.travel.ui.achievements

import android.content.Context
import android.content.Intent
import android.graphics.drawable.GradientDrawable
import android.os.Bundle
import android.text.TextUtils
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.widget.FrameLayout
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.TextView
import androidx.core.content.ContextCompat
import androidx.lifecycle.lifecycleScope
import top.qxwkstudio.travel.R
import top.qxwkstudio.travel.data.CheckinRepo
import top.qxwkstudio.travel.data.CityStore
import top.qxwkstudio.travel.data.TripRepo
import top.qxwkstudio.travel.data.db.AppDatabase
import top.qxwkstudio.travel.data.db.CheckinEntity
import top.qxwkstudio.travel.data.db.CheckinSource
import top.qxwkstudio.travel.data.db.TripEntity
import top.qxwkstudio.travel.databinding.ActivityAchievementDetailBinding
import top.qxwkstudio.travel.databinding.ItemAchievementBinding
import top.qxwkstudio.travel.logic.Achievements
import top.qxwkstudio.travel.logic.AchievementsEnglish
import top.qxwkstudio.travel.logic.Dates
import top.qxwkstudio.travel.logic.Money
import top.qxwkstudio.travel.logic.Provinces
import top.qxwkstudio.travel.logic.Timeline
import top.qxwkstudio.travel.ui.common.LocalizedActivity
import top.qxwkstudio.travel.ui.common.Palette
import top.qxwkstudio.travel.ui.common.WatermarkLayout
import top.qxwkstudio.travel.ui.common.applyEdgeToEdge
import top.qxwkstudio.travel.ui.common.runIo
import top.qxwkstudio.travel.ui.trips.CheckinDetailActivity
import top.qxwkstudio.travel.ui.trips.TripDetailActivity

/** 成就详情：第一张卡沿用成就页卡片，下面列出符合成就的打卡或足迹。 */
class AchievementDetailActivity : LocalizedActivity() {

    private lateinit var binding: ActivityAchievementDetailBinding
    private var allEvidence: List<Evidence> = emptyList()
    private var tripSeqByUuid: Map<String, Int> = emptyMap()
    private var firstVisitIds: Set<Long> = emptySet()
    private var targetProgress = 0
    private var unlockedAtValue = 0L
    private var visibleCount = 0

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        Palette.apply(this)
        binding = ActivityAchievementDetailBinding.inflate(layoutInflater)
        applyEdgeToEdge(binding.topBar.root, binding.scroll)
        setContentView(binding.root)

        binding.topBar.title.setText(R.string.ach_detail_title)
        binding.topBar.btnBack.visibility = View.VISIBLE
        binding.topBar.btnBack.setOnClickListener { finish() }
        binding.topBar.btnMenu.visibility = View.GONE
        binding.topBar.btnSaveIcon.visibility = View.GONE

        val code = intent.getStringExtra(EXTRA_CODE).orEmpty()
        val def = Achievements.categories
            .flatMap { it.items }
            .firstOrNull { it.code == code }
        if (def == null) {
            finish()
            return
        }
        val english = resources.configuration.locales[0].language == "en"
        val name = if (english) AchievementsEnglish.name(def.code, def.name) else def.name
        val desc = if (english) AchievementsEnglish.desc(def.code, def.desc) else def.desc

        val done = intent.getBooleanExtra(EXTRA_DONE, false)
        val progress = intent.getIntExtra(EXTRA_PROGRESS, 0)
        targetProgress = progress
        val target = intent.getIntExtra(EXTRA_TARGET, 1)
        val unlockedAt = intent.getLongExtra(EXTRA_UNLOCKED_AT, 0L)
        unlockedAtValue = unlockedAt
        val milestone = intent.getIntExtra(EXTRA_MILESTONE, 0)
        val iconRes = intent.getIntExtra(EXTRA_ICON, R.drawable.ic_achievement)

        bindAchievementCard(name, desc, done, progress, target, unlockedAt, milestone, iconRes)
        binding.textEvidenceTitle.setText(R.string.ach_detail_evidence_title)
        binding.textMore.setOnClickListener {
            visibleCount += PAGE_SIZE
            renderEvidence()
        }
        loadEvidence(def.rule)
    }

    private fun bindAchievementCard(
        name: String,
        desc: String,
        done: Boolean,
        progress: Int,
        target: Int,
        unlockedAt: Long,
        milestone: Int,
        iconRes: Int,
    ) {
        val card = ItemAchievementBinding.inflate(layoutInflater, binding.cardContainer, false)
        binding.cardContainer.addView(card.root)
        val b = card
        b.root.alpha = if (done) 1f else 0.55f
        b.root.isClickable = false
        if (milestone > 0) {
            b.icon.visibility = View.GONE
            b.textMilestone.visibility = View.VISIBLE
            b.textMilestone.text = milestone.toString()
        } else {
            b.icon.visibility = View.VISIBLE
            b.textMilestone.visibility = View.GONE
            b.icon.setImageResource(iconRes)
        }
        b.textName.text = name
        b.textDesc.text = desc
        if (done && unlockedAt > 0L) {
            b.textDate.visibility = View.VISIBLE
            b.textDate.text = getString(R.string.ach_unlocked_at, Dates.ymd(unlockedAt))
            b.checkBadge.visibility = View.VISIBLE
        } else {
            b.textDate.visibility = View.GONE
            b.checkBadge.visibility = View.GONE
        }
        b.bar.max = target.coerceAtLeast(1)
        b.bar.progress = progress
        b.textProgress.text = getString(R.string.ach_progress, progress, target)
        b.textProgress.setTextColor(
            if (done) Palette.accent(this@AchievementDetailActivity)
            else ContextCompat.getColor(this@AchievementDetailActivity, R.color.muted_fg),
        )
    }

    private sealed interface Evidence {
        data class Trip(val trip: TripEntity) : Evidence
        data class Checkin(val checkin: CheckinEntity) : Evidence
    }

    private fun loadEvidence(rule: Achievements.Rule) {
        lifecycleScope.runIo({
            val db = AppDatabase.get(applicationContext)
            val checkins = CheckinRepo.listChronological(db)
            val trips = TripRepo.list(db)
            val firstIds = checkins.groupBy { it.cityName }.values
                .mapNotNull { visits -> visits.minByOrNull { it.checkinAt }?.id }
                .toSet()
            Triple(
                limitToProgress(rule, buildEvidence(rule, checkins, trips), targetProgress, unlockedAtValue),
                trips.associate { it.uuid to it.seqNo },
                firstIds,
            )
        }) { result ->
            val payload = result.getOrNull() ?: return@runIo
            allEvidence = payload.first
            tripSeqByUuid = payload.second
            firstVisitIds = payload.third
            visibleCount = PAGE_SIZE
            renderEvidence()
        }
    }

    /** 只展示已经计入进度的那部分记录；城市场次按城市去重。 */
    private fun limitToProgress(
        rule: Achievements.Rule,
        evidence: List<Evidence>,
        progress: Int,
        unlockedAt: Long,
    ): List<Evidence> {
        if (progress <= 0) return emptyList()
        return when (rule) {
            is Achievements.Rule.CityCount,
            is Achievements.Rule.AllOf,
            is Achievements.Rule.AnyOf,
            -> evidence.filterIsInstance<Evidence.Checkin>()
                .groupBy { it.checkin.cityName }
                .values
                .mapNotNull { visits -> visits.minByOrNull { it.checkin.checkinAt } }
                .sortedBy { it.checkin.checkinAt }
                .take(progress)
            is Achievements.Rule.CheckinCount,
            is Achievements.Rule.TripCount,
            is Achievements.Rule.CityRepeat,
            is Achievements.Rule.RatedCount,
            is Achievements.Rule.RatedCountAtMost,
            -> evidence.take(progress)
            // 花费/时长/评分是「达到阈值」型：只展示真正促成达成的那条（同一时刻可多条）
            else -> if (unlockedAt > 0) {
                evidence.filter { it.time == unlockedAt }
            } else {
                evidence
            }
        }
    }

    private val Evidence.time: Long
        get() = when (this) {
            is Evidence.Trip -> trip.endTime
            is Evidence.Checkin -> checkin.checkinAt
        }

    private fun buildEvidence(
        rule: Achievements.Rule,
        checkins: List<CheckinEntity>,
        trips: List<TripEntity>,
    ): List<Evidence> = when (rule) {
        is Achievements.Rule.CityCount -> checkins.sortedBy { it.checkinAt }.map(Evidence::Checkin)
        is Achievements.Rule.AllOf -> checkins
            .filter { it.cityName in rule.cities }
            .sortedBy { it.checkinAt }
            .map(Evidence::Checkin)
        is Achievements.Rule.AnyOf -> checkins
            .filter { it.cityName in rule.cities }
            .sortedBy { it.checkinAt }
            .map(Evidence::Checkin)
        is Achievements.Rule.CheckinCount -> checkins.sortedBy { it.checkinAt }.map(Evidence::Checkin)
        is Achievements.Rule.TripCount -> trips.sortedBy { it.startTime }.map(Evidence::Trip)
        is Achievements.Rule.CityRepeat -> {
            val grouped = checkins.groupBy { it.cityName }
            val need = targetProgress.coerceAtLeast(1)
            // 与判定逻辑一致：取「第 need 次到访最早发生」的那座城市
            val triggering = grouped.values
                .map { visits -> visits.sortedBy { it.checkinAt } }
                .filter { it.size >= need }
                .minByOrNull { it[need - 1].checkinAt }
                ?: grouped.maxByOrNull { it.value.size }?.value?.sortedBy { it.checkinAt }
            triggering.orEmpty().map(Evidence::Checkin)
        }
        is Achievements.Rule.TripCostAtLeast ->
            trips.filter { it.totalCostCents >= rule.yuan * 100 }
                .sortedBy { it.startTime }
                .map(Evidence::Trip)
        is Achievements.Rule.TripDurationAtLeast -> {
            val dayMillis = 24L * 60 * 60 * 1000
            trips.filter { (it.endTime - it.startTime) / dayMillis >= rule.days }
                .sortedBy { it.startTime }
                .map(Evidence::Trip)
        }
        is Achievements.Rule.RatingAtLeast ->
            checkins.filter { (it.rating ?: 0) >= rule.score }
                .sortedBy { it.checkinAt }
                .map(Evidence::Checkin)
        is Achievements.Rule.RatedCount ->
            checkins.filter { (it.rating ?: 0) >= rule.minScore }
                .sortedBy { it.checkinAt }
                .map(Evidence::Checkin)
        is Achievements.Rule.RatingAtMost ->
            checkins.filter { (it.rating ?: Int.MAX_VALUE) <= rule.score }
                .sortedBy { it.checkinAt }
                .map(Evidence::Checkin)
        is Achievements.Rule.RatedCountAtMost ->
            checkins.filter { (it.rating ?: Int.MAX_VALUE) <= rule.maxScore }
                .sortedBy { it.checkinAt }
                .map(Evidence::Checkin)
    }

    private fun renderEvidence() {
        binding.evidenceList.removeAllViews()
        val shown = allEvidence.take(visibleCount)
        binding.textEvidenceEmpty.visibility = if (allEvidence.isEmpty()) View.VISIBLE else View.GONE
        shown.forEach { evidence ->
            binding.evidenceList.addView(
                when (evidence) {
                    is Evidence.Trip -> tripCard(evidence.trip)
                    is Evidence.Checkin -> checkinCard(evidence.checkin)
                },
            )
        }
        val remaining = allEvidence.size - shown.size
        binding.textMore.visibility = if (remaining > 0) View.VISIBLE else View.GONE
        binding.textMore.text = getString(R.string.ach_detail_more)
    }

    private fun checkinCard(checkin: CheckinEntity): View {
        val derived = checkin.source == CheckinSource.DERIVED
        val stripeRes = if (derived) R.color.stripe_derived else R.color.stripe_manual
        val (root, content) = cardWithStripe(stripeRes, checkin.province)
        val header = row()
        header.addView(badge(
            if (derived) {
                getString(
                    R.string.trips_derived_seq,
                    checkin.tripUuid?.let { tripSeqByUuid[it] } ?: 0,
                    checkin.segmentIndex + 1,
                )
            } else {
                getString(R.string.trips_trip_seq, checkin.seqNo)
            },
            stripeRes,
        ))
        header.addView(text(CityStore.displayName(this, checkin.cityName), 15f, bold = true).apply {
            setPadding(dp(8), 0, 0, 0)
            maxLines = 1
            ellipsize = TextUtils.TruncateAt.END
        })
        if (checkin.province.isNotBlank()) {
            header.addView(dot())
            header.addView(text(CityStore.provinceDisplay(this, checkin.province), 11f).apply {
                setTextColor(ContextCompat.getColor(this@AchievementDetailActivity, R.color.text_tertiary))
                maxLines = 1
                ellipsize = TextUtils.TruncateAt.END
            })
        }
        checkin.amountCents?.takeIf { it > 0 }?.let { header.addView(costBadge(it)) }
        header.addView(spacer())
        if (checkin.id in firstVisitIds) header.addView(firstVisitChip())
        header.addView(menuPlaceholder())
        content.addView(header)

        val second = row(topMargin = 10)
        val companion = iconText(R.drawable.ic_person, checkin.companions?.takeIf { it.isNotBlank() } ?: "-")
        companion.layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f)
        second.addView(companion)
        second.addView(View(this).apply { layoutParams = LinearLayout.LayoutParams(dp(12), 1) })
        val right = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
        }
        right.addView(iconText(R.drawable.ic_star, checkin.rating?.let { getString(R.string.rating_value, it) } ?: "-"))
        right.addView(dot())
        right.addView(iconText(
            R.drawable.ic_calendar,
            checkin.stayDays?.let { getString(R.string.home_days_value, it.toString()) } ?: "-",
        ))
        right.addView(dot())
        right.addView(iconText(R.drawable.ic_calendar, Dates.ymd(checkin.checkinAt)))
        second.addView(right)
        content.addView(second)
        root.setOnClickListener {
            startActivity(CheckinDetailActivity.intent(this, checkin.id))
        }
        return root
    }

    private fun tripCard(trip: TripEntity): View {
        val (root, content) = cardWithStripe(R.color.stripe_trip)
        val header = row()
        header.addView(badge(getString(R.string.trips_trip_seq, trip.seqNo), R.color.stripe_trip))
        header.addView(text(trip.title.ifBlank { getString(R.string.trips_trip_empty_title) }, 15f, bold = true).apply {
            setPadding(dp(8), 0, 0, 0)
            maxLines = 1
            ellipsize = TextUtils.TruncateAt.END
        })
        if (trip.totalCostCents > 0) header.addView(costBadge(trip.totalCostCents))
        header.addView(spacer())
        header.addView(menuPlaceholder())
        content.addView(header)

        val timeline = Timeline.decode(trip.timeline)
        val meta = row(topMargin = 8)
        val cities = timeline?.segments.orEmpty()
            .map { CityStore.displayName(this, it.city) }
            .distinct()
            .joinToString(" · ")
            .ifBlank { "-" }
        val cityView = iconText(R.drawable.ic_city, cities)
        cityView.layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f)
        meta.addView(cityView)
        meta.addView(View(this).apply { layoutParams = LinearLayout.LayoutParams(dp(12), 1) })
        if (timeline != null) {
            meta.addView(iconText(
                R.drawable.ic_luggage,
                getString(R.string.trips_meta_counts, timeline.cityCount, timeline.eventCount),
            ))
        }
        meta.addView(iconText(R.drawable.ic_calendar, Dates.ymd(trip.startTime)).apply {
            setPadding(dp(10), 0, 0, 0)
        })
        content.addView(meta)
        root.setOnClickListener {
            startActivity(TripDetailActivity.intent(this, trip.id))
        }
        return root
    }

    /** 与行程页同款：左侧色条 + 水印 + 内容列。 */
    private fun cardWithStripe(stripeRes: Int, province: String? = null): Pair<LinearLayout, LinearLayout> {
        val root = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            setBackgroundResource(R.drawable.bg_card)
            clipToOutline = true
            isClickable = true
            isFocusable = true
            layoutParams = LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT,
            ).apply { bottomMargin = dp(10) }
        }
        root.addView(View(this).apply {
            setBackgroundResource(R.drawable.bg_card_stripe)
            backgroundTintList = android.content.res.ColorStateList.valueOf(
                ContextCompat.getColor(this@AchievementDetailActivity, stripeRes),
            )
            layoutParams = LinearLayout.LayoutParams(dp(5), ViewGroup.LayoutParams.MATCH_PARENT)
        })
        val frame = WatermarkLayout(this).apply {
            layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f)
            watermarkText = Provinces.abbr(province.orEmpty())
            watermarkSizeSp = 90f
            setWatermarkColor(ContextCompat.getColor(this@AchievementDetailActivity, stripeRes))
        }
        val content = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            layoutParams = FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT,
            )
            setPadding(dp(12), dp(8), dp(12), dp(12))
        }
        frame.addView(content)
        root.addView(frame)
        return root to content
    }

    private fun row(topMargin: Int = 0): LinearLayout = LinearLayout(this).apply {
        orientation = LinearLayout.HORIZONTAL
        gravity = Gravity.CENTER_VERTICAL
        if (topMargin > 0) setPadding(0, dp(topMargin), 0, 0)
    }

    /** 详情页不显示三点菜单，但保留与行程页菜单相同的 40dp 占位，头部高度一致。 */
    private fun menuPlaceholder(): View = View(this).apply {
        layoutParams = LinearLayout.LayoutParams(dp(40), dp(40))
    }

    private fun firstVisitChip(): TextView = TextView(this).apply {
        setText(R.string.first_visit)
        textSize = 11f
        setTextColor(ContextCompat.getColor(this@AchievementDetailActivity, R.color.first_visit))
        setBackgroundResource(R.drawable.bg_first_visit)
        setPadding(dp(7), dp(2), dp(7), dp(2))
        isSingleLine = true
        layoutParams = LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.WRAP_CONTENT,
            ViewGroup.LayoutParams.WRAP_CONTENT,
        ).apply { marginEnd = dp(6) }
    }

    private fun badge(text: String, colorRes: Int): TextView = TextView(this).apply {
        this.text = text
        textSize = 11f
        typeface = android.graphics.Typeface.DEFAULT_BOLD
        setTextColor(ContextCompat.getColor(this@AchievementDetailActivity, R.color.on_accent))
        setPadding(dp(7), dp(2), dp(7), dp(2))
        background = GradientDrawable().apply {
            cornerRadius = dp(6).toFloat()
            setColor(ContextCompat.getColor(this@AchievementDetailActivity, colorRes))
        }
    }

    private fun costBadge(cents: Int): TextView = TextView(this).apply {
        text = getString(R.string.home_cost_value, Money.yuan(cents))
        textSize = 11f
        typeface = android.graphics.Typeface.DEFAULT_BOLD
        setTextColor(ContextCompat.getColor(this@AchievementDetailActivity, R.color.on_accent))
        setPadding(dp(7), dp(2), dp(7), dp(2))
        background = GradientDrawable().apply {
            cornerRadius = dp(6).toFloat()
            setColor(ContextCompat.getColor(this@AchievementDetailActivity, R.color.badge_cost))
        }
        layoutParams = LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.WRAP_CONTENT,
            ViewGroup.LayoutParams.WRAP_CONTENT,
        ).apply { marginStart = dp(12) }
    }

    private fun text(value: String, size: Float, bold: Boolean = false): TextView = TextView(this).apply {
        text = value
        textSize = size
        if (bold) typeface = android.graphics.Typeface.DEFAULT_BOLD
        setTextColor(ContextCompat.getColor(this@AchievementDetailActivity, R.color.fg))
    }

    private fun dot(): TextView = TextView(this).apply {
        text = "·"
        textSize = 12f
        setTextColor(ContextCompat.getColor(this@AchievementDetailActivity, R.color.text_tertiary))
        setPadding(dp(3), 0, dp(3), 0)
    }

    private fun spacer(): View = View(this).apply {
        layoutParams = LinearLayout.LayoutParams(0, 1, 1f)
    }



    private fun iconText(icon: Int, value: String): LinearLayout = LinearLayout(this).apply {
        orientation = LinearLayout.HORIZONTAL
        gravity = Gravity.CENTER_VERTICAL
        addView(ImageView(this@AchievementDetailActivity).apply {
            setImageResource(icon)
            imageTintList = android.content.res.ColorStateList.valueOf(
                ContextCompat.getColor(this@AchievementDetailActivity, R.color.text_tertiary),
            )
            layoutParams = LinearLayout.LayoutParams(dp(13), dp(13))
        })
        addView(TextView(this@AchievementDetailActivity).apply {
            text = value
            textSize = 12f
            setTextColor(ContextCompat.getColor(this@AchievementDetailActivity, R.color.text_secondary))
            setPadding(dp(4), 0, 0, 0)
            maxLines = 1
            ellipsize = TextUtils.TruncateAt.END
        })
    }

    private fun dp(value: Int): Int = (value * resources.displayMetrics.density).toInt()

    companion object {
        private const val PAGE_SIZE = 10
        private const val EXTRA_CODE = "achievement_code"
        private const val EXTRA_DONE = "achievement_done"
        private const val EXTRA_PROGRESS = "achievement_progress"
        private const val EXTRA_TARGET = "achievement_target"
        private const val EXTRA_UNLOCKED_AT = "achievement_unlocked_at"
        private const val EXTRA_MILESTONE = "achievement_milestone"
        private const val EXTRA_ICON = "achievement_icon"

        fun intent(
            context: Context,
            code: String,
            done: Boolean,
            progress: Int,
            target: Int,
            unlockedAt: Long,
            milestone: Int,
            iconRes: Int,
        ): Intent = Intent(context, AchievementDetailActivity::class.java)
            .putExtra(EXTRA_CODE, code)
            .putExtra(EXTRA_DONE, done)
            .putExtra(EXTRA_PROGRESS, progress)
            .putExtra(EXTRA_TARGET, target)
            .putExtra(EXTRA_UNLOCKED_AT, unlockedAt)
            .putExtra(EXTRA_MILESTONE, milestone)
            .putExtra(EXTRA_ICON, iconRes)
    }
}
