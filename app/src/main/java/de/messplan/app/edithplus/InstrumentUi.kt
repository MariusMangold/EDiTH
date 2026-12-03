package de.messplan.app.edithplus

import android.content.Context
import android.content.res.ColorStateList
import android.graphics.Color
import android.graphics.Typeface
import android.graphics.drawable.ColorDrawable
import android.graphics.drawable.GradientDrawable
import android.graphics.drawable.RippleDrawable
import android.text.TextUtils
import android.util.TypedValue
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.widget.BaseAdapter
import android.widget.Button
import android.widget.EditText
import android.widget.LinearLayout
import android.widget.ListView
import android.widget.RadioButton
import android.widget.ScrollView
import android.widget.TextView
import kotlin.math.roundToInt

internal class InstrumentUi(private val context: Context) {
    val background = Color.rgb(16, 25, 35)
    val surface = Color.rgb(25, 39, 55)
    val raised = Color.rgb(33, 51, 70)
    val outline = Color.rgb(61, 81, 103)
    val ink = Color.rgb(243, 247, 252)
    val muted = Color.rgb(174, 193, 212)
    val mint = Color.rgb(154, 237, 211)
    val amber = Color.rgb(249, 203, 140)
    private val mintInk = Color.rgb(11, 42, 37)

    fun dp(value: Int): Int = (value * context.resources.displayMetrics.density).roundToInt()

    fun column() = LinearLayout(context).apply { orientation = LinearLayout.VERTICAL }

    fun row() = LinearLayout(context).apply {
        orientation = LinearLayout.HORIZONTAL
        gravity = Gravity.CENTER_VERTICAL
    }

    fun padding(view: View, horizontal: Int, vertical: Int) {
        view.setPadding(dp(horizontal), dp(vertical), dp(horizontal), dp(vertical))
    }

    fun add(column: LinearLayout, view: View, top: Int = 0) {
        column.addView(view, LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT,
            ViewGroup.LayoutParams.WRAP_CONTENT,
        ).apply { topMargin = dp(top) })
    }

    fun weight(row: LinearLayout, view: View, left: Int = 0) {
        row.addView(view, LinearLayout.LayoutParams(
            0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f,
        ).apply { marginStart = dp(left) })
    }

    fun text(
        value: CharSequence,
        size: Int = 16,
        color: Int = ink,
        bold: Boolean = false,
        mono: Boolean = false,
    ) = TextView(context).apply {
        text = value
        setTextSize(TypedValue.COMPLEX_UNIT_SP, size.toFloat())
        setTextColor(color)
        typeface = when {
            mono -> Typeface.MONOSPACE
            bold -> Typeface.create("sans-serif-medium", Typeface.NORMAL)
            else -> Typeface.create("sans-serif", Typeface.NORMAL)
        }
        includeFontPadding = false
        setLineSpacing(dp(2).toFloat(), 1f)
    }

    fun label(value: String, color: Int = mint) = text(value, 12, color, bold = true).apply {
        letterSpacing = 0.1f
    }

    fun heading(value: String, size: Int = 32) = text(value, size, bold = true).apply {
        androidx.core.view.ViewCompat.setAccessibilityHeading(this, true)
    }

    fun card(fill: Int = surface, border: Int = outline) = column().apply {
        background = rounded(fill, 18, border)
        padding(this, 16, 16)
    }

    fun button(value: String, primary: Boolean = false, action: () -> Unit) =
        Button(context).apply {
            text = value
            isAllCaps = false
            letterSpacing = 0f
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 15f)
            setTextColor(if (primary) mintInk else ink)
            typeface = Typeface.create("sans-serif-medium", Typeface.NORMAL)
            minHeight = dp(48)
            minimumHeight = dp(48)
            minWidth = 0
            minimumWidth = 0
            gravity = Gravity.CENTER
            stateListAnimator = null
            backgroundTintList = null
            background = ripple(
                if (primary) mint else raised,
                12,
                if (primary) null else outline,
                if (primary) Color.argb(48, 11, 42, 37) else Color.argb(38, 243, 247, 252),
            )
            padding(this, 12, 10)
            setOnClickListener { action() }
        }

    fun navigationButton(value: String, action: () -> Unit) = button(value, action = action).apply {
        background = ripple(Color.TRANSPARENT, 12, null, Color.argb(36, 243, 247, 252))
        setTextColor(muted)
    }

    fun radio(value: String) = RadioButton(context).apply {
        id = View.generateViewId()
        text = value
        setTextSize(TypedValue.COMPLEX_UNIT_SP, 15f)
        setTextColor(ink)
        buttonTintList = ColorStateList(
            arrayOf(intArrayOf(android.R.attr.state_checked), intArrayOf()),
            intArrayOf(mint, muted),
        )
        minimumHeight = dp(48)
    }

    fun search(hintText: String, initial: String) = EditText(context).apply {
        hint = hintText
        setText(initial)
        setSelection(text.length)
        setTextSize(TypedValue.COMPLEX_UNIT_SP, 16f)
        setTextColor(ink)
        setHintTextColor(muted)
        background = rounded(surface, 12, outline)
        minHeight = dp(50)
        setSingleLine()
        inputType = android.text.InputType.TYPE_CLASS_TEXT or
            android.text.InputType.TYPE_TEXT_FLAG_NO_SUGGESTIONS
        imeOptions = android.view.inputmethod.EditorInfo.IME_ACTION_SEARCH
        padding(this, 14, 10)
    }

    fun scroll(content: View) = ScrollView(context).apply {
        clipToPadding = false
        isFillViewport = true
        addView(content, ViewGroup.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT,
        ))
    }

    private inner class SourceRow(singleLine: Boolean) : LinearLayout(context) {
        private val lineNumber = text("", 12, mono = true)
        private val instruction = text("", 13, mono = true)

        init {
            orientation = HORIZONTAL
            gravity = Gravity.TOP
            padding(this, 10, 9)
            addView(lineNumber, LinearLayout.LayoutParams(dp(42), ViewGroup.LayoutParams.WRAP_CONTENT)
                .apply { topMargin = dp(2) })
            if (singleLine) {
                minimumHeight = dp(48)
                instruction.maxLines = 1
                instruction.ellipsize = TextUtils.TruncateAt.END
            }
            addView(instruction, LinearLayout.LayoutParams(
                0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f,
            ))
        }

        fun bind(number: Int, source: String, active: Boolean, inList: Boolean) {
            lineNumber.text = number.toString()
            lineNumber.setTextColor(if (active) mint else muted)
            instruction.text = source.trim().ifEmpty { "(blank line)" }
            background = if (active) rounded(raised, 8, mint) else null
            isFocusable = active && !inList
            contentDescription = when {
                active -> "Active line $number, ${instruction.text}"
                inList -> "Line $number, ${instruction.text}"
                else -> null
            }
            val accessibility = if (contentDescription == null) IMPORTANT_FOR_ACCESSIBILITY_AUTO else IMPORTANT_FOR_ACCESSIBILITY_NO
            lineNumber.importantForAccessibility = accessibility
            instruction.importantForAccessibility = accessibility
        }
    }

    fun codeRow(number: Int, source: String, active: Boolean, singleLine: Boolean = false): View =
        SourceRow(singleLine).apply { bind(number, source, active, inList = false) }

    fun instructionList(lines: List<String>, activeLine: Int, select: (Int) -> Unit) = ListView(context).apply {
        contentDescription = "Script lines"
        isNestedScrollingEnabled = true
        isFastScrollEnabled = true
        isScrollbarFadingEnabled = false
        divider = ColorDrawable(outline)
        dividerHeight = dp(1)
        adapter = object : BaseAdapter() {
            override fun getCount() = lines.size
            override fun getItem(position: Int) = lines[position]
            override fun getItemId(position: Int) = position.toLong()
            override fun getView(position: Int, convertView: View?, parent: ViewGroup): View {
                val row = convertView as? SourceRow ?: SourceRow(singleLine = false).apply { minimumHeight = dp(48) }
                row.bind(position + 1, lines[position], position + 1 == activeLine, inList = true)
                return row
            }
        }
        setOnItemClickListener { _, _, position, _ -> select(position + 1) }
        setSelectionFromTop(activeLine - 1, dp(48 * minOf(activeLine - 1, 2)))
    }

    fun rounded(fill: Int, radius: Int, border: Int? = null) = GradientDrawable().apply {
        setColor(fill)
        cornerRadius = dp(radius).toFloat()
        if (border != null) setStroke(dp(1), border)
    }

    private fun ripple(fill: Int, radius: Int, border: Int?, pressed: Int) = RippleDrawable(
        ColorStateList.valueOf(pressed),
        rounded(fill, radius, border),
        rounded(Color.WHITE, radius),
    )
}
