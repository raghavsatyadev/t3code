package expo.modules.t3agentnotifications

import android.app.Activity
import android.app.NotificationManager
import android.content.res.Configuration
import android.graphics.Color
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.os.Bundle
import android.text.Editable
import android.text.TextWatcher
import android.util.TypedValue
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.widget.Button
import android.widget.EditText
import android.widget.FrameLayout
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import org.json.JSONArray
import org.json.JSONObject

/**
 * Lightweight translucent bottom-sheet overlay launched from an "Answer" notification action.
 * Renders full, scrollable question text, option labels + descriptions, multi-select, and
 * optional custom input without bringing the main T3 Code app to the foreground.
 */
class AgentQuickAnswerActivity : Activity() {
  private lateinit var threadPath: String
  private lateinit var payload: QuickInputPayload
  private var notificationTag: String? = null
  private var notificationId: Int = 0

  private val selectedByQuestion = mutableMapOf<String, MutableList<String>>()
  private val customTextByQuestion = mutableMapOf<String, String>()
  private val optionCardsByQuestion = mutableMapOf<String, MutableList<OptionCardBinding>>()
  private lateinit var submitButton: Button

  private data class OptionCardBinding(
    val option: QuickInputOption,
    val container: LinearLayout,
    val indicator: TextView
  )

  private var isDark: Boolean = true
  private var surfaceColor: Int = 0
  private var cardBgColor: Int = 0
  private var cardSelectedBgColor: Int = 0
  private var borderColor: Int = 0
  private var accentColor: Int = 0
  private var textPrimary: Int = 0
  private var textSecondary: Int = 0

  override fun onCreate(savedInstanceState: Bundle?) {
    super.onCreate(savedInstanceState)
    threadPath = intent.getStringExtra(AgentQuickInput.EXTRA_THREAD_PATH)
      ?.takeIf { it.startsWith("/threads/") }
      ?: run { finish(); return }
    val rawPayload = intent.getStringExtra(AgentQuickInput.EXTRA_INPUT_PAYLOAD)
    payload = AgentQuickInput.parsePayload(rawPayload) ?: run { finish(); return }
    val threadTitle = intent.getStringExtra(AgentQuickInput.EXTRA_THREAD_TITLE).orEmpty().ifBlank { "Question" }
    val projectName = intent.getStringExtra(AgentQuickInput.EXTRA_PROJECT).orEmpty()
    notificationTag = intent.getStringExtra(AgentQuickInput.EXTRA_NOTIFICATION_TAG)
    notificationId = intent.getIntExtra(AgentQuickInput.EXTRA_NOTIFICATION_ID, 0)

    resolveColors()
    setContentView(buildContentView(threadTitle, projectName))
    updateSubmitState()
  }

  private fun resolveColors() {
    val nightMask = resources.configuration.uiMode and Configuration.UI_MODE_NIGHT_MASK
    isDark = nightMask == Configuration.UI_MODE_NIGHT_YES
    surfaceColor = if (isDark) Color.parseColor("#1A1B1E") else Color.parseColor("#FFFFFF")
    cardBgColor = if (isDark) Color.parseColor("#25272C") else Color.parseColor("#F4F5F7")
    cardSelectedBgColor = if (isDark) Color.parseColor("#1F2B3D") else Color.parseColor("#E8F0FE")
    borderColor = if (isDark) Color.parseColor("#353840") else Color.parseColor("#D8DCE3")
    accentColor = Color.parseColor("#60A5FA")
    textPrimary = if (isDark) Color.parseColor("#F3F4F6") else Color.parseColor("#111827")
    textSecondary = if (isDark) Color.parseColor("#9CA3AF") else Color.parseColor("#4B5563")
  }

  private fun buildContentView(threadTitle: String, projectName: String): View {
    val root = FrameLayout(this).apply {
      layoutParams = ViewGroup.LayoutParams(
        ViewGroup.LayoutParams.MATCH_PARENT,
        ViewGroup.LayoutParams.MATCH_PARENT
      )
      setOnClickListener { finish() }
    }

    val sheet = LinearLayout(this).apply {
      orientation = LinearLayout.VERTICAL
      background = GradientDrawable().apply {
        setColor(surfaceColor)
        cornerRadii = floatArrayOf(dp(24).toFloat(), dp(24).toFloat(), dp(24).toFloat(), dp(24).toFloat(), 0f, 0f, 0f, 0f)
      }
      setPadding(dp(20), dp(12), dp(20), dp(20))
      isClickable = true
      isFocusable = true
    }

    val maxSheetHeight = (resources.displayMetrics.heightPixels * 0.82f).toInt()
    val sheetParams = FrameLayout.LayoutParams(
      ViewGroup.LayoutParams.MATCH_PARENT,
      ViewGroup.LayoutParams.WRAP_CONTENT,
      Gravity.BOTTOM
    )
    root.addView(sheet, sheetParams)

    // Drag handle pill
    val handle = View(this).apply {
      background = GradientDrawable().apply {
        setColor(borderColor)
        cornerRadius = dp(2).toFloat()
      }
    }
    sheet.addView(
      handle,
      LinearLayout.LayoutParams(dp(38), dp(4)).apply {
        gravity = Gravity.CENTER_HORIZONTAL
        bottomMargin = dp(14)
      }
    )

    // Header: thread title + project subtitle
    sheet.addView(
      TextView(this).apply {
        text = threadTitle
        setTextColor(textPrimary)
        setTextSize(TypedValue.COMPLEX_UNIT_SP, 17f)
        setTypeface(null, Typeface.BOLD)
      }
    )
    if (projectName.isNotBlank()) {
      sheet.addView(
        TextView(this).apply {
          text = projectName
          setTextColor(textSecondary)
          setTextSize(TypedValue.COMPLEX_UNIT_SP, 12f)
        },
        LinearLayout.LayoutParams(
          ViewGroup.LayoutParams.MATCH_PARENT,
          ViewGroup.LayoutParams.WRAP_CONTENT
        ).apply { topMargin = dp(2); bottomMargin = dp(12) }
      )
    }

    // Scrollable questions container
    val scrollContent = LinearLayout(this).apply {
      orientation = LinearLayout.VERTICAL
    }
    payload.questions.forEachIndexed { idx, question ->
      if (idx > 0) {
        val divider = View(this).apply { setBackgroundColor(borderColor) }
        scrollContent.addView(
          divider,
          LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, dp(1)).apply {
            topMargin = dp(14)
            bottomMargin = dp(14)
          }
        )
      }
      scrollContent.addView(buildQuestionBlock(question))
    }

    val scrollView = ScrollView(this).apply {
      isVerticalScrollBarEnabled = true
      addView(scrollContent)
    }
    sheet.addView(
      scrollView,
      LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f).apply {
        topMargin = dp(6)
        bottomMargin = dp(14)
      }
    )
    sheet.addOnLayoutChangeListener { v, _, _, _, _, _, _, _, _ ->
      if (v.height > maxSheetHeight) {
        v.layoutParams = (v.layoutParams as FrameLayout.LayoutParams).apply {
          height = maxSheetHeight
        }
      }
    }

    // Bottom action bar: Cancel + Submit
    val actionsRow = LinearLayout(this).apply {
      orientation = LinearLayout.HORIZONTAL
      gravity = Gravity.END
    }
    val cancelBtn = Button(this).apply {
      text = "Cancel"
      isAllCaps = false
      setTextColor(textSecondary)
      background = roundedRect(Color.TRANSPARENT, borderColor, dp(1), dp(12))
      setPadding(dp(18), dp(10), dp(18), dp(10))
      setOnClickListener { finish() }
    }
    submitButton = Button(this).apply {
      text = "Submit"
      isAllCaps = false
      setTextColor(Color.WHITE)
      background = roundedRect(accentColor, accentColor, 0, dp(12))
      setPadding(dp(22), dp(10), dp(22), dp(10))
      setOnClickListener { submitAnswers() }
    }
    actionsRow.addView(
      cancelBtn,
      LinearLayout.LayoutParams(
        ViewGroup.LayoutParams.WRAP_CONTENT,
        ViewGroup.LayoutParams.WRAP_CONTENT
      ).apply { marginEnd = dp(10) }
    )
    actionsRow.addView(
      submitButton,
      LinearLayout.LayoutParams(
        ViewGroup.LayoutParams.WRAP_CONTENT,
        ViewGroup.LayoutParams.WRAP_CONTENT
      )
    )
    sheet.addView(actionsRow)

    return root
  }

  private fun buildQuestionBlock(question: QuickInputQuestion): View {
    val block = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
    if (question.header.isNotBlank()) {
      block.addView(
        TextView(this).apply {
          text = question.header.uppercase()
          setTextColor(accentColor)
          setTextSize(TypedValue.COMPLEX_UNIT_SP, 11f)
          setTypeface(null, Typeface.BOLD)
          letterSpacing = 0.06f
        },
        LinearLayout.LayoutParams(
          ViewGroup.LayoutParams.MATCH_PARENT,
          ViewGroup.LayoutParams.WRAP_CONTENT
        ).apply { bottomMargin = dp(4) }
      )
    }

    block.addView(
      TextView(this).apply {
        text = question.question
        setTextColor(textPrimary)
        setTextSize(TypedValue.COMPLEX_UNIT_SP, 15f)
        setLineSpacing(dp(2).toFloat(), 1f)
        setTextIsSelectable(true)
      },
      LinearLayout.LayoutParams(
        ViewGroup.LayoutParams.MATCH_PARENT,
        ViewGroup.LayoutParams.WRAP_CONTENT
      ).apply { bottomMargin = dp(10) }
    )

    val bindings = mutableListOf<OptionCardBinding>()
    optionCardsByQuestion[question.id] = bindings

    question.options.forEach { option ->
      val card = LinearLayout(this).apply {
        orientation = LinearLayout.HORIZONTAL
        gravity = Gravity.CENTER_VERTICAL
        setPadding(dp(14), dp(12), dp(14), dp(12))
        background = roundedRect(cardBgColor, borderColor, dp(1), dp(14))
      }
      val indicator = TextView(this).apply {
        text = if (question.multiSelect) "☐" else "○"
        setTextColor(textSecondary)
        setTextSize(TypedValue.COMPLEX_UNIT_SP, 17f)
      }
      card.addView(
        indicator,
        LinearLayout.LayoutParams(
          ViewGroup.LayoutParams.WRAP_CONTENT,
          ViewGroup.LayoutParams.WRAP_CONTENT
        ).apply { marginEnd = dp(12) }
      )

      val textCol = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
      textCol.addView(
        TextView(this).apply {
          text = option.label
          setTextColor(textPrimary)
          setTextSize(TypedValue.COMPLEX_UNIT_SP, 14f)
          setTypeface(null, Typeface.BOLD)
        }
      )
      if (option.description.isNotBlank() && !option.description.equals(option.label, ignoreCase = true)) {
        textCol.addView(
          TextView(this).apply {
            text = option.description
            setTextColor(textSecondary)
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 13f)
            setLineSpacing(dp(1).toFloat(), 1f)
          },
          LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT,
            ViewGroup.LayoutParams.WRAP_CONTENT
          ).apply { topMargin = dp(3) }
        )
      }
      card.addView(
        textCol,
        LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f)
      )

      val binding = OptionCardBinding(option = option, container = card, indicator = indicator)
      bindings.add(binding)
      card.setOnClickListener {
        toggleOption(question, option)
      }

      block.addView(
        card,
        LinearLayout.LayoutParams(
          ViewGroup.LayoutParams.MATCH_PARENT,
          ViewGroup.LayoutParams.WRAP_CONTENT
        ).apply { bottomMargin = dp(8) }
      )
    }

    if (question.allowCustomAnswer) {
      val input = EditText(this).apply {
        hint = "Or type a custom answer…"
        setHintTextColor(textSecondary)
        setTextColor(textPrimary)
        setTextSize(TypedValue.COMPLEX_UNIT_SP, 14f)
        background = roundedRect(cardBgColor, borderColor, dp(1), dp(12))
        setPadding(dp(14), dp(11), dp(14), dp(11))
        addTextChangedListener(object : TextWatcher {
          override fun beforeTextChanged(s: CharSequence?, start: Int, count: Int, after: Int) = Unit
          override fun onTextChanged(s: CharSequence?, start: Int, before: Int, count: Int) = Unit
          override fun afterTextChanged(s: Editable?) {
            customTextByQuestion[question.id] = s?.toString().orEmpty()
            updateSubmitState()
          }
        })
      }
      block.addView(
        input,
        LinearLayout.LayoutParams(
          ViewGroup.LayoutParams.MATCH_PARENT,
          ViewGroup.LayoutParams.WRAP_CONTENT
        ).apply { topMargin = dp(4) }
      )
    }

    return block
  }

  private fun toggleOption(question: QuickInputQuestion, option: QuickInputOption) {
    val selected = selectedByQuestion.getOrPut(question.id) { mutableListOf() }
    if (question.multiSelect) {
      if (selected.contains(option.value)) {
        selected.remove(option.value)
      } else {
        selected.add(option.value)
      }
    } else {
      selected.clear()
      selected.add(option.value)
    }
    refreshOptionCards(question)
    updateSubmitState()
  }

  private fun refreshOptionCards(question: QuickInputQuestion) {
    val selected = selectedByQuestion[question.id].orEmpty()
    optionCardsByQuestion[question.id].orEmpty().forEach { binding ->
      val isSelected = binding.option.value in selected
      binding.container.background = roundedRect(
        fill = if (isSelected) cardSelectedBgColor else cardBgColor,
        stroke = if (isSelected) accentColor else borderColor,
        strokeWidth = dp(if (isSelected) 2 else 1),
        radius = dp(14)
      )
      binding.indicator.text = when {
        question.multiSelect && isSelected -> "☑"
        question.multiSelect -> "☐"
        isSelected -> "●"
        else -> "○"
      }
      binding.indicator.setTextColor(if (isSelected) accentColor else textSecondary)
    }
  }

  private fun updateSubmitState() {
    val allAnswered = payload.questions.all { q ->
      val picked = selectedByQuestion[q.id].orEmpty().isNotEmpty()
      val custom = customTextByQuestion[q.id]?.trim().orEmpty().isNotEmpty()
      picked || custom
    }
    submitButton.isEnabled = allAnswered
    submitButton.alpha = if (allAnswered) 1f else 0.45f
  }

  private fun submitAnswers() {
    val answers = JSONObject()
    for (q in payload.questions) {
      val picked = selectedByQuestion[q.id].orEmpty()
      val custom = customTextByQuestion[q.id]?.trim().orEmpty()
      if (q.multiSelect) {
        val list = JSONArray()
        picked.forEach { list.put(it) }
        if (custom.isNotEmpty()) list.put(custom)
        if (list.length() == 0) return
        answers.put(q.id, list)
      } else {
        val value = custom.ifEmpty { picked.firstOrNull().orEmpty() }
        if (value.isEmpty()) return
        answers.put(q.id, value)
      }
    }
    val payloadJson = JSONObject()
      .put("requestId", payload.requestId)
      .put("answers", answers)
      .toString()
    AgentActionQueue.enqueue(this, "user_input", threadPath, payloadJson)
    notificationTag?.takeIf { it != AgentNotifications.ACTIVITY_TAG }?.let { tag ->
      getSystemService(NotificationManager::class.java).cancel(tag, notificationId)
    }
    finish()
  }

  private fun roundedRect(fill: Int, stroke: Int, strokeWidth: Int, radius: Int): GradientDrawable =
    GradientDrawable().apply {
      setColor(fill)
      if (strokeWidth > 0) setStroke(strokeWidth, stroke)
      cornerRadius = radius.toFloat()
    }

  private fun dp(value: Int): Int =
    TypedValue.applyDimension(TypedValue.COMPLEX_UNIT_DIP, value.toFloat(), resources.displayMetrics).toInt()
}
