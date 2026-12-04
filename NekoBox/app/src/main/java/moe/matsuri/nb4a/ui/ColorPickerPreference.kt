package moe.matsuri.nb4a.ui

import android.content.Context
import android.content.res.ColorStateList
import android.graphics.Color
import android.graphics.drawable.GradientDrawable
import android.graphics.drawable.RippleDrawable
import android.text.InputFilter
import android.text.InputType
import android.util.AttributeSet
import android.view.Gravity
import android.view.View
import android.view.ViewGroup.LayoutParams.MATCH_PARENT
import android.view.ViewGroup.LayoutParams.WRAP_CONTENT
import android.view.WindowManager
import android.widget.FrameLayout
import android.widget.LinearLayout
import android.widget.ScrollView
import androidx.appcompat.app.AlertDialog
import androidx.appcompat.widget.AppCompatEditText
import androidx.appcompat.widget.AppCompatImageButton
import androidx.core.content.ContextCompat
import androidx.core.content.res.TypedArrayUtils
import androidx.core.view.setPadding
import androidx.core.widget.doAfterTextChanged
import androidx.preference.Preference
import androidx.preference.PreferenceViewHolder
import com.google.android.material.color.MaterialColors
import com.google.android.material.dialog.MaterialAlertDialogBuilder
import io.nekohasekai.sagernet.R
import io.nekohasekai.sagernet.utils.Theme
import io.nekohasekai.sagernet.utils.ThemeColor
import io.nekohasekai.sagernet.widget.VpnToggle
import io.nekohasekai.sagernet.widget.withDialogBackdrop
import java.util.Locale
import kotlin.math.roundToInt

class ColorPickerPreference @JvmOverloads constructor(
    context: Context,
    attrs: AttributeSet? = null,
    defStyle: Int = TypedArrayUtils.getAttr(
        context, androidx.preference.R.attr.editTextPreferenceStyle, android.R.attr.editTextPreferenceStyle,
    ),
) : Preference(context, attrs, defStyle) {
    private var openDialog: AlertDialog? = null
    internal var onThemeSaved: (() -> Unit)? = null

    override fun onBindViewHolder(holder: PreferenceViewHolder) {
        super.onBindViewHolder(holder)
        val frame = holder.findViewById(android.R.id.widget_frame) as LinearLayout
        val color = ThemeColor.customColor(getPersistedInt(0))
            ?: MaterialColors.getColor(context, R.attr.colorPrimary, Color.TRANSPARENT)
        frame.removeAllViews()
        frame.addView(FrameLayout(context).apply {
            addView(View(context).apply {
                background = circle(color)
                importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO
            }, FrameLayout.LayoutParams(dp(20), dp(20), Gravity.CENTER))
        }, LinearLayout.LayoutParams(dp(36), dp(40)))
        frame.visibility = View.VISIBLE
    }

    override fun onClick() {
        showPalette()
    }

    override fun onDetached() {
        openDialog?.dismiss()
        openDialog = null
        super.onDetached()
    }

    private fun showPalette() {
        val selected = getPersistedInt(0)
        val custom = ThemeColor.customColor(selected)
        val panelColor = color(R.color.vpn_bar_panel)
        val panelInk = color(R.color.vpn_bar_text)
        val body = dialogBody(preview(custom ?: color(R.color.vpn_bar_button),
            custom?.let(ThemeColor::contrastingInk) ?: color(R.color.vpn_bar_button_ink)))
        val presets = context.resources.getIntArray(R.array.material_colors)
        val grid = LinearLayout(context).apply { orientation = LinearLayout.VERTICAL }
        val activePreset = selected.takeIf { it in 1..presets.size } ?: Theme.PINK_SSR
        val initialColor = custom ?: presets[activePreset - 1]
        val add = AppCompatImageButton(context).apply {
            id = R.id.theme_color_add
            contentDescription = context.getString(R.string.custom_theme_color)
            setImageResource(R.drawable.ic_baseline_add_24)
            imageTintList = ColorStateList.valueOf(panelInk)
            setPadding(dp(9))
            background = swatchBackground(panelColor, panelInk)
            setOnClickListener {
                openDialog?.dismiss()
                showSpectrum(initialColor)
            }
        }
        for (row in (0..presets.size).chunked(4)) {
            grid.addView(LinearLayout(context).apply {
                row.forEach { index ->
                    addView(FrameLayout(context).apply {
                        val swatch = if (index == 0) add else View(context).apply {
                            val color = presets[index - 1]
                            isSelected = index == activePreset
                            isFocusable = true
                            contentDescription = hex(color)
                            background = swatchBackground(color, ThemeColor.contrastingInk(color), isSelected)
                            setOnClickListener { saveSelection(index) }
                        }
                        addView(swatch, FrameLayout.LayoutParams(dp(42), dp(42), Gravity.CENTER))
                    }, LinearLayout.LayoutParams(0, dp(50), 1f))
                }
                repeat(4 - row.size) { addView(View(context), LinearLayout.LayoutParams(0, 0, 1f)) }
            }, LinearLayout.LayoutParams(MATCH_PARENT, WRAP_CONTENT))
        }
        body.addView(PickerScrollView(context, dp(204)).apply {
            id = R.id.theme_palette_scroll
            background = ContextCompat.getDrawable(context, R.drawable.bg_pre26_inset_field)
            clipToOutline = true
            setPadding(dp(4))
            addView(grid, FrameLayout.LayoutParams(MATCH_PARENT, WRAP_CONTENT))
        }, LinearLayout.LayoutParams(MATCH_PARENT, WRAP_CONTENT))
        showDialog(MaterialAlertDialogBuilder(context).setTitle(title).setView(body)
            .setNegativeButton(android.R.string.cancel, null))
    }

    private fun showSpectrum(initialColor: Int) {
        val preview = preview(initialColor, ThemeColor.contrastingInk(initialColor))
        val spectrum = ThemeSpectrumView(context, initialColor).apply { id = R.id.theme_color_spectrum }
        val hexInput = AppCompatEditText(context).apply {
            id = R.id.theme_color_hex
            inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_FLAG_NO_SUGGESTIONS
            filters = arrayOf(InputFilter.LengthFilter(7))
            isSingleLine = true
            setText(hex(initialColor))
            contentDescription = context.getString(R.string.theme_color_hex)
            setPadding(dp(10))
            background = ContextCompat.getDrawable(context, R.drawable.bg_pre26_inset_field)
        }
        val controls = LinearLayout(context).apply {
            orientation = LinearLayout.VERTICAL
            addView(spectrum, LinearLayout.LayoutParams(MATCH_PARENT, dp(190)))
            addView(hexInput, LinearLayout.LayoutParams(MATCH_PARENT, WRAP_CONTENT).apply { topMargin = dp(6) })
        }
        val body = dialogBody(preview).apply {
            isFocusableInTouchMode = true
            addView(ScrollView(context).apply {
                addView(controls, FrameLayout.LayoutParams(MATCH_PARENT, WRAP_CONTENT))
            }, LinearLayout.LayoutParams(MATCH_PARENT, WRAP_CONTENT))
            requestFocus()
        }
        var updatingHex = false
        spectrum.onColorChanged = { color ->
            preview.setPreviewColor(color, ThemeColor.contrastingInk(color))
            updatingHex = true
            hexInput.setText(hex(color))
            hexInput.setSelection(hexInput.length())
            updatingHex = false
        }
        hexInput.doAfterTextChanged { text ->
            if (!updatingHex) parseHex(text)?.let { color ->
                hexInput.error = null
                spectrum.setColor(color)
                preview.setPreviewColor(color, ThemeColor.contrastingInk(color))
            }
        }
        val dialog = showDialog(MaterialAlertDialogBuilder(context).setTitle(R.string.custom_theme_color).setView(body)
            .setNegativeButton(android.R.string.cancel, null).setPositiveButton(R.string.save, null))
        dialog.getButton(AlertDialog.BUTTON_POSITIVE).setOnClickListener {
            val color = parseHex(hexInput.text)
            if (color == null) hexInput.error = context.getString(R.string.theme_color_hex_error)
            else saveSelection(ThemeColor.customSelection(color))
        }
    }

    private fun showDialog(builder: AlertDialog.Builder): AlertDialog = builder.create().withDialogBackdrop().apply {
        openDialog = this
        setOnDismissListener { if (openDialog === this) openDialog = null }
        window?.setSoftInputMode(WindowManager.LayoutParams.SOFT_INPUT_STATE_ALWAYS_HIDDEN or
            WindowManager.LayoutParams.SOFT_INPUT_ADJUST_RESIZE)
        show()
    }

    private fun saveSelection(selection: Int) {
        if (selection == getPersistedInt(0)) {
            openDialog?.dismiss()
            return
        }
        if (!callChangeListener(selection) || !persistInt(selection)) return
        openDialog?.dismiss()
        notifyChanged()
        onThemeSaved?.invoke()
    }

    private fun dialogBody(preview: VpnToggle) = LinearLayout(context).apply {
        orientation = LinearLayout.VERTICAL
        setPadding(dp(24), 0, dp(24), dp(8))
        addView(FrameLayout(context).apply {
            addView(preview, FrameLayout.LayoutParams(dp(64), dp(64), Gravity.CENTER))
        }, LinearLayout.LayoutParams(MATCH_PARENT, dp(100)))
    }

    private fun preview(fill: Int, ink: Int) = VpnToggle(context, preview = true).apply {
        id = R.id.theme_color_preview
        setPreviewColor(fill, ink)
    }

    private fun swatchBackground(fill: Int, ink: Int, checked: Boolean = false): RippleDrawable {
        val shape = circle(fill).apply { if (checked) setStroke(dp(2), ink) }
        return RippleDrawable(ColorStateList.valueOf((ink and 0xffffff) or 0x32000000), shape, null)
    }

    private fun circle(fill: Int) = GradientDrawable().apply {
        shape = GradientDrawable.OVAL
        setColor(fill)
    }

    private fun hex(color: Int) = String.format(Locale.ROOT, "#%06X", color and 0xffffff)

    private fun parseHex(value: CharSequence?): Int? = value?.toString()?.removePrefix("#")
        ?.takeIf { it.length == 6 && it.all { c -> c in '0'..'9' || c.uppercaseChar() in 'A'..'F' } }
        ?.toIntOrNull(16)?.let(ThemeColor::customSelection)

    private fun dp(value: Int) = (value * context.resources.displayMetrics.density).roundToInt()
    private fun color(id: Int) = ContextCompat.getColor(context, id)

    private class PickerScrollView(context: Context, private val maxHeight: Int) : ScrollView(context) {
        override fun onMeasure(widthMeasureSpec: Int, heightMeasureSpec: Int) {
            val limit = if (MeasureSpec.getMode(heightMeasureSpec) == MeasureSpec.UNSPECIFIED) maxHeight
                else minOf(MeasureSpec.getSize(heightMeasureSpec), maxHeight)
            super.onMeasure(widthMeasureSpec, MeasureSpec.makeMeasureSpec(limit, MeasureSpec.AT_MOST))
        }
    }
}
