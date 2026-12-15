package expo.modules.t3agentnotifications

import androidx.car.app.CarContext
import androidx.car.app.CarToast
import androidx.car.app.Screen
import androidx.car.app.model.Action
import androidx.car.app.model.CarColor
import androidx.car.app.model.GridItem
import androidx.car.app.model.GridTemplate
import androidx.car.app.model.Header
import androidx.car.app.model.ItemList
import androidx.car.app.model.ListTemplate
import androidx.car.app.model.LongMessageTemplate
import androidx.car.app.model.MessageTemplate
import androidx.car.app.model.Pane
import androidx.car.app.model.PaneTemplate
import androidx.car.app.model.ParkedOnlyOnClickListener
import androidx.car.app.model.Row
import androidx.car.app.model.SearchTemplate
import androidx.car.app.model.SectionedItemList
import androidx.car.app.model.Template
import androidx.car.app.versioning.CarAppApiLevels
import androidx.lifecycle.DefaultLifecycleObserver
import androidx.lifecycle.LifecycleOwner
import org.json.JSONArray
import org.json.JSONObject

internal class ThreadDetailScreen(
  carContext: CarContext,
  private val initialThread: CarThreadSummary
) : Screen(carContext) {
  private var statusOverride: String? = null
  private var questionIndex: Int = 0
  private val collectedAnswers = linkedMapOf<String, Any>()
  private val selectedMultiValues = linkedSetOf<String>()
  private var unsubscribe: (() -> Unit)? = null

  init {
    lifecycle.addObserver(object : DefaultLifecycleObserver {
      override fun onStart(owner: LifecycleOwner) {
        unsubscribe = CarThreadStore.addThreadListener { invalidate() }
      }

      override fun onStop(owner: LifecycleOwner) {
        unsubscribe?.invoke()
        unsubscribe = null
      }
    })
  }

  override fun onGetTemplate(): Template {
    val thread = CarThreadStore.loadThreads(carContext)
      .firstOrNull { it.path == initialThread.path }
      ?: initialThread

    val inputPayload = if (thread.phase == "waiting_for_input" && statusOverride == null) {
      AgentQuickInput.parsePayload(thread.inputPayload)
    } else {
      null
    }
    if (inputPayload != null) {
      val safeIndex = questionIndex.coerceIn(0, inputPayload.questions.lastIndex)
      val question = inputPayload.questions[safeIndex]
      val totalQuestions = inputPayload.questions.size
      if (totalQuestions == 1 && question.options.size == 2 &&
        AgentQuickInput.isDirectInlineCandidate(inputPayload)
      ) {
        return buildTwoButtonQuestionTemplate(thread, inputPayload, question)
      }
      if (isGridOptionCandidate(question)) {
        return buildGridOptionTemplate(thread, inputPayload, question, safeIndex, totalQuestions)
      }
      if (question.options.isNotEmpty()) {
        return buildOptionListTemplate(thread, inputPayload, question, safeIndex, totalQuestions)
      }
    }

    if (thread.phase == "waiting_for_approval" && statusOverride == null) {
      return buildApprovalTemplate(thread)
    }

    return buildStatusPaneTemplate(thread)
  }

  private fun isGridOptionCandidate(question: QuickInputQuestion): Boolean {
    if (question.multiSelect) return false
    if (question.options.size !in 2..4) return false
    return question.options.all { opt ->
      val labelLen = AgentQuickInput.inlineButtonLabel(opt).length
      val descBlankOrShort = opt.description.isBlank() ||
        opt.description.equals(opt.label, ignoreCase = true) ||
        opt.description.length <= 36
      labelLen <= 28 && descBlankOrShort
    }
  }

  private fun buildApprovalTemplate(thread: CarThreadSummary): Template {
    val prompt = thread.detail.ifBlank { "Approval needed for ${thread.title}" }
    val approvePayload = thread.requestId?.let { JSONObject().put("requestId", it).toString() }
    val headerBuilder = Header.Builder()
      .setTitle(thread.title)
      .setStartHeaderAction(Action.BACK)
    if (prompt.length > 100 && carContext.carAppApiLevel >= CarAppApiLevels.LEVEL_2) {
      headerBuilder.addEndHeaderAction(
        Action.Builder()
          .setIcon(T3CarIcons.expand(carContext))
          .setOnClickListener {
            screenManager.push(FullMessageScreen(carContext, thread, prompt, isApproval = true))
          }
          .build()
      )
    }
    headerBuilder.addEndHeaderAction(buildReplyHeaderAction(thread))

    return MessageTemplate.Builder(prompt)
      .setHeader(headerBuilder.build())
      .setIcon(T3CarIcons.forThread(carContext, thread))
      .addAction(
        Action.Builder()
          .setTitle("Approve")
          .setFlags(Action.FLAG_PRIMARY)
          .setBackgroundColor(CarColor.GREEN)
          .setOnClickListener {
            CarThreadStore.enqueueAction(carContext, "approve", thread.path, approvePayload)
            statusOverride = "Approval sent"
            CarToast.makeText(carContext, "Approval sent", CarToast.LENGTH_SHORT).show()
            invalidate()
          }
          .build()
      )
      .addAction(
        Action.Builder()
          .setTitle("Deny")
          .setBackgroundColor(CarColor.RED)
          .setOnClickListener {
            CarThreadStore.enqueueAction(carContext, "deny", thread.path, approvePayload)
            statusOverride = "Denial sent"
            CarToast.makeText(carContext, "Denial sent", CarToast.LENGTH_SHORT).show()
            invalidate()
          }
          .build()
      )
      .build()
  }

  private fun buildTwoButtonQuestionTemplate(
    thread: CarThreadSummary,
    payload: QuickInputPayload,
    question: QuickInputQuestion
  ): Template {
    val headerBuilder = Header.Builder()
      .setTitle(question.header.ifBlank { thread.title })
      .setStartHeaderAction(Action.BACK)
    if (question.allowCustomAnswer) {
      headerBuilder.addEndHeaderAction(buildReplyHeaderAction(thread))
    }
    val builder = MessageTemplate.Builder(question.question)
      .setHeader(headerBuilder.build())
      .setIcon(T3CarIcons.forThread(carContext, thread))
    question.options.take(2).forEachIndexed { index, option ->
      val actionBuilder = Action.Builder()
        .setTitle(AgentQuickInput.inlineButtonLabel(option))
        .setOnClickListener {
          advanceOrSubmitSingle(thread, payload, question, option)
        }
      if (index == 0) {
        actionBuilder.setFlags(Action.FLAG_PRIMARY).setBackgroundColor(CarColor.BLUE)
      }
      builder.addAction(actionBuilder.build())
    }
    return builder.build()
  }

  private fun buildGridOptionTemplate(
    thread: CarThreadSummary,
    payload: QuickInputPayload,
    question: QuickInputQuestion,
    index: Int,
    total: Int
  ): Template {
    val gridBuilder = ItemList.Builder()
    question.options.take(4).forEach { option ->
      val recommended = AgentQuickInput.isRecommendedOption(option)
      val title = AgentQuickInput.inlineButtonLabel(option)
      val itemBuilder = GridItem.Builder()
        .setTitle(title)
        .setImage(T3CarIcons.optionTile(carContext, recommended), GridItem.IMAGE_TYPE_ICON)
        .setOnClickListener {
          advanceOrSubmitSingle(thread, payload, question, option)
        }
      val subtitle = when {
        option.description.isNotBlank() && !option.description.equals(option.label, ignoreCase = true) ->
          option.description
        recommended -> "Recommended"
        else -> ""
      }
      if (subtitle.isNotBlank()) {
        itemBuilder.setText(subtitle)
      }
      gridBuilder.addItem(itemBuilder.build())
    }
    val stepPrefix = if (total > 1) "${index + 1}/$total · " else ""
    val headerTitle = "$stepPrefix${question.question}"
    val headerBuilder = Header.Builder()
      .setTitle(headerTitle)
      .setStartHeaderAction(Action.BACK)
    if (question.question.length > 44 && carContext.carAppApiLevel >= CarAppApiLevels.LEVEL_2) {
      headerBuilder.addEndHeaderAction(
        Action.Builder()
          .setTitle("Read full")
          .setIcon(T3CarIcons.expand(carContext))
          .setOnClickListener {
            screenManager.push(FullMessageScreen(carContext, thread, question.question, isApproval = false))
          }
          .build()
      )
    } else if (question.allowCustomAnswer) {
      headerBuilder.addEndHeaderAction(buildReplyHeaderAction(thread))
    }
    return GridTemplate.Builder()
      .setHeader(headerBuilder.build())
      .setSingleList(gridBuilder.build())
      .build()
  }

  private fun buildOptionListTemplate(
    thread: CarThreadSummary,
    payload: QuickInputPayload,
    question: QuickInputQuestion,
    index: Int,
    total: Int
  ): Template {
    val listBuilder = ItemList.Builder()
    question.options.take(5).forEach { option ->
      val isSelected = option.value in selectedMultiValues
      val recommended = AgentQuickInput.isRecommendedOption(option)
      val rowBuilder = Row.Builder()
        .setTitle(option.label)
        .setImage(
          T3CarIcons.optionRow(carContext, question.multiSelect, isSelected, recommended),
          Row.IMAGE_TYPE_SMALL
        )
        .setOnClickListener {
          if (question.multiSelect) {
            if (isSelected) {
              selectedMultiValues.remove(option.value)
            } else {
              selectedMultiValues.add(option.value)
            }
            invalidate()
          } else {
            advanceOrSubmitSingle(thread, payload, question, option)
          }
        }
      if (option.description.isNotBlank() && !option.description.equals(option.label, ignoreCase = true)) {
        rowBuilder.addText(option.description)
      }
      listBuilder.addItem(rowBuilder.build())
    }
    val stepPrefix = if (total > 1) "Q${index + 1}/$total · " else ""
    val baseTitle = question.header.ifBlank { thread.title }
    val headerBuilder = Header.Builder()
      .setTitle("$stepPrefix$baseTitle")
      .setStartHeaderAction(Action.BACK)
    if (question.multiSelect && selectedMultiValues.isNotEmpty()) {
      val cta = if (index < total - 1) {
        "Next (${selectedMultiValues.size})"
      } else {
        "Submit (${selectedMultiValues.size})"
      }
      headerBuilder.addEndHeaderAction(
        Action.Builder()
          .setTitle(cta)
          .setFlags(Action.FLAG_PRIMARY)
          .setBackgroundColor(CarColor.BLUE)
          .setOnClickListener {
            advanceOrSubmitMulti(thread, payload, question)
          }
          .build()
      )
    } else if (question.question.length > 72 && carContext.carAppApiLevel >= CarAppApiLevels.LEVEL_2) {
      headerBuilder.addEndHeaderAction(
        Action.Builder()
          .setTitle("Read full")
          .setIcon(T3CarIcons.expand(carContext))
          .setOnClickListener {
            screenManager.push(FullMessageScreen(carContext, thread, question.question, isApproval = false))
          }
          .build()
      )
    } else if (question.allowCustomAnswer) {
      headerBuilder.addEndHeaderAction(buildReplyHeaderAction(thread))
    }

    val section = SectionedItemList.create(listBuilder.build(), question.question)
    return ListTemplate.Builder()
      .setHeader(headerBuilder.build())
      .addSectionedList(section)
      .build()
  }

  private fun buildStatusPaneTemplate(thread: CarThreadSummary): Template {
    val header = Header.Builder()
      .setTitle(thread.title)
      .setStartHeaderAction(Action.BACK)
      .build()

    val paneBuilder = Pane.Builder()
      .setImage(T3CarIcons.forThread(carContext, thread))
    val statusLine = statusOverride ?: listOf(thread.status, thread.project)
      .filter { it.isNotBlank() }
      .joinToString(" · ")
      .ifBlank { "Active thread" }
    paneBuilder.addRow(
      Row.Builder()
        .setTitle(statusLine)
        .apply {
          if (thread.detail.isNotBlank()) addText(thread.detail)
        }
        .build()
    )
    paneBuilder.addAction(
      Action.Builder()
        .setTitle("Reply")
        .setIcon(T3CarIcons.reply(carContext))
        .setFlags(Action.FLAG_PRIMARY)
        .setBackgroundColor(CarColor.BLUE)
        .setOnClickListener {
          screenManager.push(ThreadReplyScreen(carContext, thread))
        }
        .build()
    )
    if (thread.detail.length > 80 && carContext.carAppApiLevel >= CarAppApiLevels.LEVEL_2) {
      paneBuilder.addAction(
        Action.Builder()
          .setTitle("Read full")
          .setIcon(T3CarIcons.expand(carContext))
          .setOnClickListener {
            screenManager.push(FullMessageScreen(carContext, thread, thread.detail, isApproval = false))
          }
          .build()
      )
    }
    return PaneTemplate.Builder(paneBuilder.build())
      .setHeader(header)
      .build()
  }

  private fun buildReplyHeaderAction(thread: CarThreadSummary): Action =
    Action.Builder()
      .setIcon(T3CarIcons.reply(carContext))
      .setOnClickListener {
        screenManager.push(ThreadReplyScreen(carContext, thread))
      }
      .build()

  private fun advanceOrSubmitSingle(
    thread: CarThreadSummary,
    payload: QuickInputPayload,
    question: QuickInputQuestion,
    option: QuickInputOption
  ) {
    collectedAnswers[question.id] = option.value
    if (questionIndex < payload.questions.lastIndex) {
      questionIndex += 1
      selectedMultiValues.clear()
      invalidate()
      return
    }
    submitCollectedAnswers(
      thread = thread,
      requestId = payload.requestId,
      confirmation = "Sent: ${AgentQuickInput.inlineButtonLabel(option)}"
    )
  }

  private fun advanceOrSubmitMulti(
    thread: CarThreadSummary,
    payload: QuickInputPayload,
    question: QuickInputQuestion
  ) {
    if (selectedMultiValues.isEmpty()) return
    val values = JSONArray()
    selectedMultiValues.forEach { values.put(it) }
    collectedAnswers[question.id] = values
    val count = selectedMultiValues.size
    selectedMultiValues.clear()
    if (questionIndex < payload.questions.lastIndex) {
      questionIndex += 1
      invalidate()
      return
    }
    submitCollectedAnswers(
      thread = thread,
      requestId = payload.requestId,
      confirmation = "Sent $count selection${if (count == 1) "" else "s"}"
    )
  }

  private fun submitCollectedAnswers(
    thread: CarThreadSummary,
    requestId: String,
    confirmation: String
  ) {
    val answersObj = JSONObject()
    collectedAnswers.forEach { (key, value) -> answersObj.put(key, value) }
    val payloadJson = JSONObject()
      .put("requestId", requestId)
      .put("answers", answersObj)
      .toString()
    CarThreadStore.enqueueAction(carContext, "user_input", thread.path, payloadJson)
    collectedAnswers.clear()
    questionIndex = 0
    statusOverride = confirmation
    CarToast.makeText(carContext, confirmation, CarToast.LENGTH_SHORT).show()
    invalidate()
  }
}

internal class FullMessageScreen(
  carContext: CarContext,
  private val thread: CarThreadSummary,
  private val fullMessage: String,
  private val isApproval: Boolean
) : Screen(carContext) {
  override fun onGetTemplate(): Template {
    val builder = LongMessageTemplate.Builder(fullMessage.ifBlank { thread.status })
      .setTitle(thread.title)
      .setHeaderAction(Action.BACK)
    if (isApproval) {
      val approvePayload = thread.requestId?.let { JSONObject().put("requestId", it).toString() }
      builder.addAction(
        Action.Builder()
          .setTitle("Approve")
          .setFlags(Action.FLAG_PRIMARY)
          .setBackgroundColor(CarColor.GREEN)
          .setOnClickListener(
            ParkedOnlyOnClickListener.create {
              CarThreadStore.enqueueAction(carContext, "approve", thread.path, approvePayload)
              CarToast.makeText(carContext, "Approval sent", CarToast.LENGTH_SHORT).show()
              screenManager.pop()
            }
          )
          .build()
      )
      builder.addAction(
        Action.Builder()
          .setTitle("Deny")
          .setBackgroundColor(CarColor.RED)
          .setOnClickListener(
            ParkedOnlyOnClickListener.create {
              CarThreadStore.enqueueAction(carContext, "deny", thread.path, approvePayload)
              CarToast.makeText(carContext, "Denial sent", CarToast.LENGTH_SHORT).show()
              screenManager.pop()
            }
          )
          .build()
      )
    } else {
      builder.addAction(
        Action.Builder()
          .setTitle("Reply")
          .setFlags(Action.FLAG_PRIMARY)
          .setBackgroundColor(CarColor.BLUE)
          .setOnClickListener(
            ParkedOnlyOnClickListener.create {
              screenManager.push(ThreadReplyScreen(carContext, thread))
            }
          )
          .build()
      )
    }
    return builder.build()
  }
}

internal class ThreadReplyScreen(
  carContext: CarContext,
  private val thread: CarThreadSummary
) : Screen(carContext) {
  private var query: String = ""

  override fun onGetTemplate(): Template {
    val suggestions = listOf(
      "Looks good, proceed",
      "Pause and wait for me",
      "Retry the last step"
    ).filter { query.isBlank() || it.contains(query, ignoreCase = true) }

    val listBuilder = ItemList.Builder()
      .setNoItemsMessage("Speak or submit your message")
    if (query.isNotBlank()) {
      listBuilder.addItem(
        Row.Builder()
          .setTitle("Send: \"$query\"")
          .setImage(T3CarIcons.reply(carContext), Row.IMAGE_TYPE_SMALL)
          .setOnClickListener { sendReply(query) }
          .build()
      )
    }
    suggestions.forEach { preset ->
      listBuilder.addItem(
        Row.Builder()
          .setTitle(preset)
          .setImage(T3CarIcons.reply(carContext), Row.IMAGE_TYPE_SMALL)
          .setOnClickListener { sendReply(preset) }
          .build()
      )
    }

    val callback = object : SearchTemplate.SearchCallback {
      override fun onSearchTextChanged(searchText: String) {
        query = searchText.trim()
        invalidate()
      }

      override fun onSearchSubmitted(searchText: String) {
        val text = searchText.trim()
        if (text.isNotEmpty()) {
          sendReply(text)
        }
      }
    }

    return SearchTemplate.Builder(callback)
      .setHeaderAction(Action.BACK)
      .setSearchHint("Reply to ${thread.title}…")
      .setShowKeyboardByDefault(false)
      .setItemList(listBuilder.build())
      .build()
  }

  private fun sendReply(text: String) {
    val trimmed = text.trim()
    if (trimmed.isEmpty()) return
    CarThreadStore.enqueueAction(carContext, "reply", thread.path, trimmed)
    CarToast.makeText(carContext, "Reply sent", CarToast.LENGTH_SHORT).show()
    screenManager.pop()
  }
}
