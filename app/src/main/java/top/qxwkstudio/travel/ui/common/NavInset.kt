package top.qxwkstudio.travel.ui.common

import android.view.View
import android.view.ViewGroup
import android.widget.ScrollView
import androidx.core.view.ViewCompat
import androidx.core.view.WindowInsetsCompat
import androidx.recyclerview.widget.RecyclerView
import top.qxwkstudio.travel.data.NavStyle
import top.qxwkstudio.travel.data.Prefs
import java.util.WeakHashMap

/**
 * 悬浮导航叠在内容之上时，滚动容器需要自己留出底部空间：
 * 内容仍可滚到胶囊后面，但最后一项能滚到胶囊上方。
 * 经典模式由 MainActivity 给 container 统一补 padding，这里不处理。
 */
object NavInset {

    private val bases = WeakHashMap<View, Int>()
    private val marginBases = WeakHashMap<View, Int>()

    fun apply(root: View, extraDp: Int = 68) {
        if (Prefs.navStyle != NavStyle.FLOATING) return
        root.post { applyScrollables(root, insetPx(root, extraDp)) }
    }

    fun applyBottomMargin(target: View) {
        if (Prefs.navStyle != NavStyle.FLOATING) return
        target.post {
            val lp = target.layoutParams as? ViewGroup.MarginLayoutParams ?: return@post
            val base = marginBases[target] ?: lp.bottomMargin
            marginBases[target] = base
            lp.bottomMargin = base + insetPx(target, 68)
            target.layoutParams = lp
        }
    }

    private fun applyScrollables(view: View, inset: Int) {
        when (view) {
            is RecyclerView -> padBottom(view, inset)
            is ScrollView -> padBottom(view, inset)
            is androidx.core.widget.NestedScrollView -> padBottom(view, inset)
            is ViewGroup -> {
                for (i in 0 until view.childCount) applyScrollables(view.getChildAt(i), inset)
            }
        }
    }

    private fun padBottom(view: View, inset: Int) {
        val base = bases[view] ?: view.paddingBottom
        bases[view] = base
        (view as? ViewGroup)?.clipToPadding = false
        view.setPadding(view.paddingLeft, view.paddingTop, view.paddingRight, base + inset)
    }

    private fun insetPx(view: View, extraDp: Int): Int {
        val bottomInset = ViewCompat.getRootWindowInsets(view)
            ?.getInsets(WindowInsetsCompat.Type.systemBars())
            ?.bottom ?: 0
        return (extraDp * view.resources.displayMetrics.density).toInt() + bottomInset
    }
}
