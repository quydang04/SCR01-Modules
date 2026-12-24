package com.scr01.utilities.ui

import android.content.Context
import android.graphics.Color
import android.graphics.Typeface
import android.text.InputType
import android.text.method.HideReturnsTransformationMethod
import android.text.method.PasswordTransformationMethod
import android.util.TypedValue
import android.view.Gravity
import android.widget.EditText
import android.widget.ImageButton
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.TextView
import androidx.core.content.ContextCompat
import com.scr01.utilities.R

object OneUiInputBuilder {

    fun createForm(context: Context, currentBannerText: String? = null): LinearLayout {
        val dp = context.resources.displayMetrics.density
        val padH = (20 * dp).toInt()
        val padTop = (14 * dp).toInt()
        val padBot = (4 * dp).toInt()

        val form = LinearLayout(context).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(padH, padTop, padH, padBot)
        }

        if (!currentBannerText.isNullOrBlank()) {
            val banner = TextView(context).apply {
                text = currentBannerText
                setBackgroundResource(R.drawable.bg_oneui_chip_active)
                setTextColor(ContextCompat.getColor(context, R.color.oneui_accent))
                setTextSize(TypedValue.COMPLEX_UNIT_SP, 12f)
                typeface = Typeface.create("sans-serif-medium", Typeface.NORMAL)
                setPadding((12 * dp).toInt(), (8 * dp).toInt(), (12 * dp).toInt(), (8 * dp).toInt())
                layoutParams = LinearLayout.LayoutParams(
                    LinearLayout.LayoutParams.MATCH_PARENT,
                    LinearLayout.LayoutParams.WRAP_CONTENT
                ).apply {
                    bottomMargin = (12 * dp).toInt()
                }
            }
            form.addView(banner)
        }
        return form
    }

    fun addField(
        form: LinearLayout,
        label: String,
        hint: String,
        initialValue: String = "",
        inputType: Int = InputType.TYPE_CLASS_TEXT
    ): EditText {
        val ctx = form.context
        val dp = ctx.resources.displayMetrics.density
        val isPassword = (inputType and InputType.TYPE_TEXT_VARIATION_PASSWORD) == InputType.TYPE_TEXT_VARIATION_PASSWORD

        val tvLabel = TextView(ctx).apply {
            text = label
            setTextColor(ContextCompat.getColor(ctx, R.color.oneui_text_secondary))
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 12f)
            typeface = Typeface.create("sans-serif-medium", Typeface.NORMAL)
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                LinearLayout.LayoutParams.WRAP_CONTENT
            ).apply {
                bottomMargin = (5 * dp).toInt()
            }
        }
        form.addView(tvLabel)

        val et = EditText(ctx).apply {
            this.hint = hint
            this.inputType = inputType
            setTextColor(ContextCompat.getColor(ctx, R.color.oneui_text_primary))
            setHintTextColor(ContextCompat.getColor(ctx, R.color.oneui_input_hint))
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 14f)
            isSingleLine = (inputType and InputType.TYPE_TEXT_FLAG_MULTI_LINE) == 0
            if (isPassword) {
                transformationMethod = PasswordTransformationMethod.getInstance()
            }
            if (initialValue.isNotEmpty()) {
                setText(initialValue)
                setSelection(initialValue.length)
            }
        }

        if (isPassword) {
            val wrapper = LinearLayout(ctx).apply {
                orientation = LinearLayout.HORIZONTAL
                gravity = Gravity.CENTER_VERTICAL
                minimumHeight = (46 * dp).toInt()
                setBackgroundResource(R.drawable.bg_input_field)
                setPadding((14 * dp).toInt(), 0, (4 * dp).toInt(), 0)
                layoutParams = LinearLayout.LayoutParams(
                    LinearLayout.LayoutParams.MATCH_PARENT,
                    LinearLayout.LayoutParams.WRAP_CONTENT
                ).apply {
                    bottomMargin = (10 * dp).toInt()
                }
            }
            et.setBackgroundColor(Color.TRANSPARENT)
            et.setPadding(0, (10 * dp).toInt(), (4 * dp).toInt(), (10 * dp).toInt())
            et.layoutParams = LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f)
            et.setOnFocusChangeListener { _, focused -> wrapper.isActivated = focused }

            var visible = false
            val btnEye = ImageButton(ctx).apply {
                val size = (40 * dp).toInt()
                layoutParams = LinearLayout.LayoutParams(size, size)
                val outValue = TypedValue()
                ctx.theme.resolveAttribute(android.R.attr.selectableItemBackgroundBorderless, outValue, true)
                setBackgroundResource(outValue.resourceId)
                scaleType = ImageView.ScaleType.FIT_CENTER
                setPadding((9 * dp).toInt(), (9 * dp).toInt(), (9 * dp).toInt(), (9 * dp).toInt())
                setImageResource(R.drawable.ic_visibility_off)
                contentDescription = "Toggle password"
                setOnClickListener {
                    visible = !visible
                    et.transformationMethod = if (visible) {
                        HideReturnsTransformationMethod.getInstance()
                    } else {
                        PasswordTransformationMethod.getInstance()
                    }
                    setImageResource(if (visible) R.drawable.ic_visibility else R.drawable.ic_visibility_off)
                    et.setSelection(et.text?.length ?: 0)
                }
            }

            wrapper.addView(et)
            wrapper.addView(btnEye)
            form.addView(wrapper)
        } else {
            et.minHeight = (46 * dp).toInt()
            et.setBackgroundResource(R.drawable.bg_input_field)
            et.setPadding((14 * dp).toInt(), (10 * dp).toInt(), (14 * dp).toInt(), (10 * dp).toInt())
            et.layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                LinearLayout.LayoutParams.WRAP_CONTENT
            ).apply {
                bottomMargin = (10 * dp).toInt()
            }
            form.addView(et)
        }
        return et
    }
}
