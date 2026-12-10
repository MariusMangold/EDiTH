package de.messplan.app.edithplus

import android.content.Context
import android.content.res.ColorStateList
import android.graphics.Typeface
import android.graphics.drawable.ColorDrawable
import android.graphics.drawable.GradientDrawable
import android.text.TextUtils
import android.util.TypedValue
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.widget.BaseAdapter
import android.widget.Button
import android.widget.EditText
import android.widget.ImageButton
import android.widget.LinearLayout
import android.widget.ListView
import android.widget.RadioButton
import android.widget.ScrollView
import android.widget.TextView
import de.messplan.app.R
import kotlin.math.roundToInt

/** Builds EDiTH+ views in the planner's style, using the planner's colors and card drawable. */
internal class InstrumentUi(private val context: Context) {
    val background = context.getColor(R.color.paper)
    val surface = context.getColor(R.color.surface)
    val outline = context.getColor(R.color.line)
    val ink = context.getColor(R.color.ink)
    val muted = context.getColor(R.color.muted)
    val accent = context.getColor(R.color.teal_dark)
    val highlight = context.getColor(R.color.teal_soft)
    val amber = context.getColor(R.color.amber)
    private val teal = context.getColor(R.color.teal)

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
            bold -> Typeface.create(Typeface.SANS_SERIF, Typeface.BOLD)
            else -> Typeface.SANS_SERIF
        }
        includeFontPadding = false
        setLineSpacing(dp(2).toFloat(), 1f)
    }

    /** A section caption such as the planner's START TIME and QUEUE labels. */
    fun label(value: String, color: Int = muted) = text(value, 12, color, bold = true).apply {
        letterSpacing = 0.12f
    }

    fun heading(value: String, size: Int = 32, color: Int = ink) = text(value, size, color, bold = true).apply {
        androidx.core.view.ViewCompat.setAccessibilityHeading(this, true)
    }

    /** The planner's white card: rounded, outlined, padded and slightly raised. */
    fun card() = column().apply {
        setBackgroundResource(R.drawable.card_background)
        elevation = dp(2).toFloat()
    }

    /** Filled teal for the main action, soft teal like the planner's Use now button otherwise. */
    fun button(value: String, primary: Boolean = false, action: () -> Unit) =
        Button(context).apply {
            text = value
            isAllCaps = false
            setTypeface(typeface, Typeface.BOLD)
            setTextColor(if (primary) surface else accent)
            backgroundTintList = ColorStateList.valueOf(if (primary) teal else highlight)
            minWidth = 0
            minimumWidth = 0
            setOnClickListener { action() }
        }

    /** A low-emphasis text action inside a page. */
    fun navigationButton(value: String, action: () -> Unit) =
        Button(context, null, android.R.attr.borderlessButtonStyle).apply {
            text = value
            isAllCaps = false
            setTypeface(typeface, Typeface.BOLD)
            setTextColor(accent)
            minWidth = 0
            minimumWidth = 0
            setOnClickListener { action() }
        }

    /** A header action like the planner's Settings and Back buttons. */
    fun headerButton(value: String, action: () -> Unit) = Button(context).apply {
        text = value
        isAllCaps = false
        setTextColor(surface)
        backgroundTintList = ColorStateList.valueOf(ink)
        minWidth = 0
        minimumWidth = 0
        setOnClickListener { action() }
    }

    /** A 48 dp borderless icon action in the accent color. */
    fun iconButton(icon: Int, description: String, action: () -> Unit) = ImageButton(context).apply {
        setImageResource(icon)
        imageTintList = ColorStateList.valueOf(accent)
        contentDescription = description
        val ripple = TypedValue()
        context.theme.resolveAttribute(android.R.attr.selectableItemBackgroundBorderless, ripple, true)
        setBackgroundResource(ripple.resourceId)
        // A 24 dp icon inside a 48 dp touch target.
        padding(this, 12, 12)
        setOnClickListener { action() }
    }

    fun radio(value: String) = RadioButton(context).apply {
        id = View.generateViewId()
        text = value
        setTextSize(TypedValue.COMPLEX_UNIT_SP, 15f)
        setTextColor(ink)
        buttonTintList = ColorStateList(
            arrayOf(intArrayOf(android.R.attr.state_checked), intArrayOf()),
            intArrayOf(teal, muted),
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
            lineNumber.setTextColor(if (active) accent else muted)
            instruction.text = source.trim().ifEmpty { "(blank line)" }
            background = if (active) rounded(highlight, 8, teal) else null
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
}
