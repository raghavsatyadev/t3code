package expo.modules.t3agentnotifications

import android.content.Intent
import android.content.pm.ApplicationInfo
import androidx.car.app.CarAppService
import androidx.car.app.CarContext
import androidx.car.app.CarToast
import androidx.car.app.Screen
import androidx.car.app.Session
import androidx.car.app.model.Action
import androidx.car.app.model.CarColor
import androidx.car.app.model.Header
import androidx.car.app.model.ItemList
import androidx.car.app.model.ListTemplate
import androidx.car.app.model.MessageTemplate
import androidx.car.app.model.Pane
import androidx.car.app.model.PaneTemplate
import androidx.car.app.model.Row
import androidx.car.app.model.SectionedItemList
import androidx.car.app.model.Template
import androidx.car.app.validation.HostValidator
import androidx.lifecycle.DefaultLifecycleObserver
import androidx.lifecycle.LifecycleOwner
import org.json.JSONArray
import org.json.JSONObject

class T3CarAppService : CarAppService() {
  override fun createHostValidator(): HostValidator {
    return if ((applicationInfo.flags and ApplicationInfo.FLAG_DEBUGGABLE) != 0) {
      HostValidator.ALLOW_ALL_HOSTS_VALIDATOR
    } else {
      HostValidator.Builder(applicationContext)
        .addAllowedHosts(androidx.car.app.R.array.hosts_allowlist_sample)
        .build()
    }
  }

  override fun onCreateSession(): Session = T3CarSession()
}

class T3CarSession : Session() {
  override fun onCreateScreen(intent: Intent): Screen = ThreadsListScreen(carContext)
}

internal class ThreadsListScreen(carContext: CarContext) : Screen(carContext) {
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
    val threads = CarThreadStore.loadThreads(carContext)
      .filter { it.phase != "completed" && !it.status.equals("Done", ignoreCase = true) }
    val listBuilder = ItemList.Builder()
      .setNoItemsMessage("No active T3 Code threads")
    threads.take(6).forEach { thread ->
      val subtitle = listOf(thread.status, thread.project)
        .filter { it.isNotBlank() }
        .joinToString(" · ")
      val rowBuilder = Row.Builder()
        .setTitle(thread.title)
        .setOnClickListener {
          screenManager.push(ThreadDetailScreen(carContext, thread))
        }
      if (subtitle.isNotBlank()) rowBuilder.addText(subtitle)
      if (thread.detail.isNotBlank() && thread.detail != thread.status) {
        rowBuilder.addText(thread.detail)
      }
      listBuilder.addItem(rowBuilder.build())
    }
    val header = Header.Builder()
      .setTitle("T3 Code")
      .setStartHeaderAction(Action.APP_ICON)
      .addEndHeaderAction(
        Action.Builder()
          .setTitle("Refresh")
          .setOnClickListener { invalidate() }
          .build()
      )
      .build()
    return ListTemplate.Builder()
      .setHeader(header)
      .setSingleList(listBuilder.build())
      .build()
  }
}

internal class ThreadDetailScreen(
  carContext: CarContext,
  private val initialThread: CarThreadSummary
) : Screen(carContext) {
  private var statusOverride: String? = null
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

    val header = Header.Builder()
      .setTitle(thread.title)
      .setStartHeaderAction(Action.BACK)
      .build()

    // Pending user-input question: render large car-sized buttons (2 short options)
    // or a full-width ListTemplate option picker (3+ or descriptive options).
    val inputPayload = if (thread.phase == "waiting_for_input" && statusOverride == null) {
      AgentQuickInput.parsePayload(thread.inputPayload)
    } else {
      null
    }
    if (inputPayload != null) {
      val question = inputPayload.questions.first()
      if (inputPayload.questions.size == 1 && question.options.size == 2 &&
        AgentQuickInput.isDirectInlineCandidate(inputPayload)
      ) {
        return buildTwoButtonQuestionTemplate(header, thread, inputPayload, question)
      }
      if (question.options.isNotEmpty()) {
        return buildOptionListTemplate(header, thread, inputPayload, question)
      }
    }

    // Pending approval: big high-contrast primary Approve + Deny buttons.
    if (thread.phase == "waiting_for_approval" && statusOverride == null) {
      val prompt = thread.detail.ifBlank { "Approval needed for ${thread.title}" }
      val approvePayload = thread.requestId?.let { JSONObject().put("requestId", it).toString() }
      return MessageTemplate.Builder(prompt)
        .setHeader(header)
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

    val paneBuilder = Pane.Builder()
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
    return PaneTemplate.Builder(paneBuilder.build())
      .setHeader(header)
      .build()
  }

  private fun buildTwoButtonQuestionTemplate(
    header: Header,
    thread: CarThreadSummary,
    payload: QuickInputPayload,
    question: QuickInputQuestion
  ): Template {
    val builder = MessageTemplate.Builder(question.question)
      .setHeader(header)
    question.options.take(2).forEachIndexed { index, option ->
      val actionBuilder = Action.Builder()
        .setTitle(AgentQuickInput.inlineButtonLabel(option))
        .setOnClickListener { submitOption(thread, payload.requestId, question.id, option) }
      if (index == 0) {
        actionBuilder.setFlags(Action.FLAG_PRIMARY).setBackgroundColor(CarColor.BLUE)
      }
      builder.addAction(actionBuilder.build())
    }
    return builder.build()
  }

  private fun buildOptionListTemplate(
    header: Header,
    thread: CarThreadSummary,
    payload: QuickInputPayload,
    question: QuickInputQuestion
  ): Template {
    val listBuilder = ItemList.Builder()
    question.options.take(5).forEach { option ->
      val isSelected = option.value in selectedMultiValues
      val prefix = when {
        question.multiSelect && isSelected -> "☑  "
        question.multiSelect -> "☐  "
        else -> "○  "
      }
      val rowBuilder = Row.Builder()
        .setTitle("$prefix${option.label}")
        .setOnClickListener {
          if (question.multiSelect) {
            if (isSelected) {
              selectedMultiValues.remove(option.value)
            } else {
              selectedMultiValues.add(option.value)
            }
            invalidate()
          } else {
            submitOption(thread, payload.requestId, question.id, option)
          }
        }
      if (option.description.isNotBlank() && !option.description.equals(option.label, ignoreCase = true)) {
        rowBuilder.addText(option.description)
      }
      listBuilder.addItem(rowBuilder.build())
    }
    val screenHeader = Header.Builder()
      .setTitle(question.header.ifBlank { thread.title })
      .setStartHeaderAction(Action.BACK)
      .apply {
        if (question.multiSelect && selectedMultiValues.isNotEmpty()) {
          addEndHeaderAction(
            Action.Builder()
              .setTitle("Submit (${selectedMultiValues.size})")
              .setFlags(Action.FLAG_PRIMARY)
              .setBackgroundColor(CarColor.BLUE)
              .setOnClickListener {
                submitMultiOptions(thread, payload.requestId, question.id)
              }
              .build()
          )
        }
      }
      .build()
    val section = SectionedItemList.create(listBuilder.build(), question.question)
    return ListTemplate.Builder()
      .setHeader(screenHeader)
      .addSectionedList(section)
      .build()
  }

  private fun submitMultiOptions(
    thread: CarThreadSummary,
    requestId: String,
    questionId: String
  ) {
    if (selectedMultiValues.isEmpty()) return
    val values = JSONArray()
    selectedMultiValues.forEach { values.put(it) }
    val payloadJson = JSONObject()
      .put("requestId", requestId)
      .put("answers", JSONObject().put(questionId, values))
      .toString()
    CarThreadStore.enqueueAction(carContext, "user_input", thread.path, payloadJson)
    val count = selectedMultiValues.size
    selectedMultiValues.clear()
    statusOverride = "Sent $count selection${if (count == 1) "" else "s"}"
    CarToast.makeText(carContext, statusOverride!!, CarToast.LENGTH_SHORT).show()
    invalidate()
  }

  private fun submitOption(
    thread: CarThreadSummary,
    requestId: String,
    questionId: String,
    option: QuickInputOption
  ) {
    val payloadJson = JSONObject()
      .put("requestId", requestId)
      .put("answers", JSONObject().put(questionId, option.value))
      .toString()
    CarThreadStore.enqueueAction(carContext, "user_input", thread.path, payloadJson)
    val label = AgentQuickInput.inlineButtonLabel(option)
    statusOverride = "Sent: $label"
    CarToast.makeText(carContext, "Sent: $label", CarToast.LENGTH_SHORT).show()
    invalidate()
  }
}
