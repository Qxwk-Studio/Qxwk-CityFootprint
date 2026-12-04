package top.qxwkstudio.travel.ui.trips

import android.os.Bundle
import android.view.View
import top.qxwkstudio.travel.R
import top.qxwkstudio.travel.databinding.ActivityGuideBinding
import top.qxwkstudio.travel.ui.common.LocalizedActivity
import top.qxwkstudio.travel.ui.common.Palette
import top.qxwkstudio.travel.ui.common.applyEdgeToEdge

/** 使用说明：只做静态展示，卡片不绑定任何点击。 */
class GuideActivity : LocalizedActivity() {

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        Palette.apply(this)
        val binding = ActivityGuideBinding.inflate(layoutInflater)
        applyEdgeToEdge(binding.topBar.root, binding.scroll)
        setContentView(binding.root)

        binding.checkinWatermark.watermarkText = "京"
        binding.checkinWatermark.watermarkSizeSp = 90f
        binding.checkinWatermark.setWatermarkColor(getColor(R.color.stripe_manual))

        binding.derivedWatermark.watermarkText = "鄂"
        binding.derivedWatermark.watermarkSizeSp = 90f
        binding.derivedWatermark.setWatermarkColor(getColor(R.color.stripe_derived))

        binding.topBar.title.setText(R.string.menu_guide)
        binding.topBar.btnBack.visibility = View.VISIBLE
        binding.topBar.btnBack.setOnClickListener { finish() }
        binding.topBar.btnMenu.visibility = View.GONE
        binding.topBar.btnSaveIcon.visibility = View.GONE
    }
}
