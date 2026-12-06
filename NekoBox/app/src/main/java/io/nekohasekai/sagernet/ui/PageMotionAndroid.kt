package io.nekohasekai.sagernet.ui

import android.content.Context
import android.provider.Settings
import android.view.animation.Interpolator
import android.view.animation.PathInterpolator
import io.nekohasekai.sagernet.widget.motionEnabled

internal fun Context.pageMotionEnabled(): Boolean = motionEnabled() &&
    Settings.Global.getFloat(contentResolver, Settings.Global.TRANSITION_ANIMATION_SCALE, 1f) > 0f

// Flutter Curves.easeOut, used by the root page view in slide mode.
internal val rootPageEaseOut: Interpolator = PathInterpolator(0f, 0f, .58f, 1f)
