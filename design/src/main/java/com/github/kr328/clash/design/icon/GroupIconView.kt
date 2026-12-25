package com.github.kr328.clash.design.icon

import android.content.Context
import android.graphics.Bitmap
import android.text.TextUtils
import android.util.AttributeSet
import android.util.TypedValue
import android.view.Gravity
import android.view.View
import android.widget.FrameLayout
import android.widget.ImageView
import android.widget.TextView
import com.google.android.material.color.MaterialColors
import java.lang.ref.WeakReference

/**
 * A proxy group's icon next to its name: an image, or the text / emoji the config has instead.
 * Takes no room while there is nothing to show, and that is also what a broken image comes to.
 */
class GroupIconView @JvmOverloads constructor(
    context: Context,
    attrs: AttributeSet? = null,
) : FrameLayout(context, attrs) {
    private val image = ImageView(context).apply { scaleType = ImageView.ScaleType.FIT_CENTER }
    private val label = TextView(context).apply {
        gravity = Gravity.CENTER
        includeFontPadding = false
        maxLines = 1
        ellipsize = TextUtils.TruncateAt.END
        setTextColor(MaterialColors.getColor(this, com.google.android.material.R.attr.colorOnSurface))
    }
    private var bound: GroupIcon? = null

    init {
        addView(image, LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.MATCH_PARENT))
        addView(label, LayoutParams(LayoutParams.WRAP_CONTENT, LayoutParams.MATCH_PARENT, Gravity.CENTER))
        // The group's name is read out right next to it.
        importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO_HIDE_DESCENDANTS
        visibility = View.GONE
    }

    /** [onShown] runs every time the icon becomes visible, at once or when the download is done. */
    fun setIcon(raw: String?, onShown: () -> Unit = {}) {
        val icon = GroupIcon.parse(raw)
        val unchanged = icon == bound && visibility == View.VISIBLE
        bound = icon
        if (unchanged) {
            onShown()
            return
        }
        when (icon) {
            null -> hide()
            is GroupIcon.Text -> {
                showText(icon.text)
                onShown()
            }
            else -> {
                val ready = GroupIconLoader.cached(icon)
                if (ready != null) {
                    showImage(ready)
                    onShown()
                    return
                }
                hide()
                if (GroupIconLoader.failedRecently(icon)) return
                val self = WeakReference(this)
                GroupIconLoader.load(context, icon) { bitmap ->
                    val view = self.get() ?: return@load
                    if (bitmap == null || view.bound != icon) return@load
                    view.showImage(bitmap)
                    onShown()
                }
            }
        }
    }

    private fun showImage(bitmap: Bitmap) {
        setSlotWidth(layoutParams?.height)
        image.setImageBitmap(bitmap)
        image.visibility = View.VISIBLE
        label.visibility = View.GONE
        visibility = View.VISIBLE
    }

    private fun showText(text: String) {
        label.text = text
        // An emoji fills the slot; a word is smaller and makes the slot as wide as it needs.
        val word = text.length > 1 && text.all { it.code < 0x2000 }
        val slot = layoutParams?.height?.takeIf { it > 0 } ?: 0
        label.setTextSize(TypedValue.COMPLEX_UNIT_PX, slot * if (word) 0.55f else 0.8f)
        label.minWidth = slot
        setSlotWidth(LayoutParams.WRAP_CONTENT)
        image.setImageDrawable(null)
        image.visibility = View.GONE
        label.visibility = View.VISIBLE
        visibility = View.VISIBLE
    }

    private fun setSlotWidth(width: Int?) {
        val params = layoutParams ?: return
        if (width == null || params.width == width) return
        params.width = width
        layoutParams = params
    }

    private fun hide() {
        image.setImageDrawable(null)
        visibility = View.GONE
    }
}
