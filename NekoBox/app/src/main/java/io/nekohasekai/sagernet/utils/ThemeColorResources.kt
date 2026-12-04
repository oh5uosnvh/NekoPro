package io.nekohasekai.sagernet.utils

import android.annotation.SuppressLint
import android.content.Context
import android.content.res.Resources
import android.content.res.loader.ResourcesLoader
import android.graphics.Color
import android.os.Build
import androidx.annotation.RequiresApi
import androidx.core.graphics.ColorUtils
import com.google.android.material.color.ColorResourcesOverride
import io.nekohasekai.sagernet.R
import java.util.WeakHashMap

/** Replace only our custom-style color slots. Built-in styles keep their resource values. */
@RequiresApi(Build.VERSION_CODES.R)
internal object ThemeColorResources {
    private var cached: Pair<Int, ResourcesLoader>? = null
    private val installed = WeakHashMap<Resources, ResourcesLoader>()

    @SuppressLint("RestrictedApi") // Use Material's color table writer in an isolated wrapper.
    fun apply(context: Context, color: Int): Boolean {
        val loader = cached?.takeIf { it.first == color }?.second ?: run {
            val wrapper = ColorResourcesOverride.getInstance()?.wrapContextIfPossible(
                context,
                mapOf(
                    R.color.custom_theme_primary to color,
                    R.color.custom_theme_on_primary to ThemeColor.contrastingInk(color),
                    R.color.custom_theme_dark to ColorUtils.blendARGB(color, Color.BLACK, .22f),
                    R.color.custom_theme_light to ColorUtils.blendARGB(color, Color.WHITE, .65f),
                ),
            ) ?: return false
            if (wrapper === context) return false
            wrapper.resources.loaders.lastOrNull()?.also { cached = color to it } ?: return false
        }
        val resources = context.resources
        installed.put(resources, loader)?.takeIf { it !== loader }?.let { resources.removeLoaders(it) }
        if (loader !in resources.loaders) resources.addLoaders(loader)
        return true
    }
}
