package expo.modules.t3agentnotifications

import android.app.NotificationManager
import android.app.PendingIntent
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.os.Build
import androidx.core.app.NotificationCompat
import org.json.JSONArray
import org.json.JSONObject

data class QuickInputOption(
  val label: String,
  val description: String,
  val value: String
)

data class QuickInputQuestion(
  val id: String,
  val header: String,
  val question: String,
  val options: List<QuickInputOption>,
  val multiSelect: Boolean,
  val allowCustomAnswer: Boolean
)

data class QuickInputPayload(
  val requestId: String,
  val questions: List<QuickInputQuestion>
)

class AgentQuickActionReceiver : BroadcastReceiver() {
  override fun onReceive(context: Context, intent: Intent) {
    AgentQuickInput.handleBroadcast(context, intent)
  }
}

/**
 * Two-tier interactive notification actions for approvals and user-input questions:
 * - Approvals: direct Approve / Deny background actions.
 * - Short single-select questions (2-3 short options, no descriptions, short prompt):
 *   direct option buttons in the notification.
 * - Anything longer (descriptions, long options/questions, 4+ options, multi-select,
 *   or multiple questions): opens the translucent [AgentQuickAnswerActivity] bottom sheet
 *   over the current app so full text is never truncated.
 */
object AgentQuickInput {
  const val KEY_REQUEST_ID = "request_id"
  const val KEY_INPUT_PAYLOAD = "input_payload"

  const val EXTRA_KIND = "t3_quick_kind"
  const val EXTRA_THREAD_PATH = "t3_quick_thread_path"
  const val EXTRA_THREAD_TITLE = "t3_quick_thread_title"
  const val EXTRA_PROJECT = "t3_quick_project"
  const val EXTRA_REQUEST_ID = "t3_quick_request_id"
  const val EXTRA_QUESTION_ID = "t3_quick_question_id"
  const val EXTRA_ANSWER_VALUE = "t3_quick_answer_value"
  const val EXTRA_INPUT_PAYLOAD = "t3_quick_input_payload"
  const val EXTRA_NOTIFICATION_TAG = "t3_quick_notification_tag"
  const val EXTRA_NOTIFICATION_ID = "t3_quick_notification_id"

  private const val MAX_INLINE_QUESTION_CHARS = 240
  private const val MAX_INLINE_OPTION_CHARS = 16

  fun parsePayload(raw: String?): QuickInputPayload? {
    if (raw.isNullOrBlank()) return null
    return try {
      val root = JSONObject(raw)
      val requestId = root.optString("requestId").trim()
      if (requestId.isEmpty()) return null
      val qArray = root.optJSONArray("questions") ?: return null
      val questions = buildList {
        for (i in 0 until qArray.length()) {
          val qObj = qArray.optJSONObject(i) ?: continue
          val id = qObj.optString("id").trim()
          val question = qObj.optString("question").trim()
          if (id.isEmpty() || question.isEmpty()) continue
          val header = qObj.optString("header").trim()
          val multiSelect = qObj.optBoolean("multiSelect", false)
          val allowCustom = qObj.optBoolean("allowCustomAnswer", true)
          val optArray = qObj.optJSONArray("options") ?: JSONArray()
          val options = buildList {
            for (j in 0 until optArray.length()) {
              val oObj = optArray.optJSONObject(j) ?: continue
              val label = oObj.optString("label").trim()
              if (label.isEmpty()) continue
              val description = oObj.optString("description").trim()
              val value = oObj.optString("value").takeIf { it.isNotEmpty() } ?: label
              add(QuickInputOption(label = label, description = description, value = value))
            }
          }
          val orderedOptions = options.sortedBy { if (isRecommendedOption(it)) 0 else 1 }
          add(
            QuickInputQuestion(
              id = id,
              header = header,
              question = question,
              options = orderedOptions,
              multiSelect = multiSelect,
              allowCustomAnswer = allowCustom
            )
          )
        }
      }
      if (questions.isEmpty()) null else QuickInputPayload(requestId = requestId, questions = questions)
    } catch (_: Exception) {
      null
    }
  }

  private val RECOMMENDED_TAG_REGEX = Regex("""\s*\(recommended\)\s*""", RegexOption.IGNORE_CASE)

  internal fun isRecommendedOption(opt: QuickInputOption): Boolean =
    RECOMMENDED_TAG_REGEX.containsMatchIn(opt.label) ||
      RECOMMENDED_TAG_REGEX.containsMatchIn(opt.description)

  internal fun inlineButtonLabel(opt: QuickInputOption): String =
    RECOMMENDED_TAG_REGEX.replace(opt.label, " ").trim().ifEmpty { opt.label }

  /**
   * True only when the full question and all options fit cleanly inside a standard
   * notification without clipping descriptions or long labels.
   */
  fun isDirectInlineCandidate(payload: QuickInputPayload): Boolean {
    if (payload.questions.size != 1) return false
    val q = payload.questions.first()
    if (q.multiSelect) return false
    if (q.options.size !in 2..3) return false
    if (q.question.length > MAX_INLINE_QUESTION_CHARS) return false
    return q.options.all { opt ->
      inlineButtonLabel(opt).length <= MAX_INLINE_OPTION_CHARS &&
        (opt.description.isBlank() || opt.description.equals(opt.label, ignoreCase = true))
    }
  }

  fun hasInteractiveInput(data: Map<String, String>): Boolean {
    val phase = data["activity_phase"]
    if (phase == "waiting_for_approval" && !data[KEY_REQUEST_ID].isNullOrBlank()) return true
    if (phase == "waiting_for_input" && parsePayload(data[KEY_INPUT_PAYLOAD]) != null) return true
    return false
  }

  fun applyToAlert(
    context: Context,
    builder: NotificationCompat.Builder,
    tag: String,
    notificationId: Int,
    threadPath: String,
    title: String,
    project: String,
    body: String,
    data: Map<String, String>
  ): Boolean {
    val phase = data["activity_phase"]
    if (phase == "waiting_for_approval") {
      val requestId = data[KEY_REQUEST_ID]?.trim()?.takeIf { it.isNotEmpty() } ?: return false
      builder.setStyle(NotificationCompat.BigTextStyle().bigText(body))
      builder.addAction(
        buildBroadcastAction(
          context = context,
          label = "Approve",
          kind = "approve",
          threadPath = threadPath,
          requestId = requestId,
          tag = tag,
          notificationId = notificationId
        )
      )
      builder.addAction(
        buildBroadcastAction(
          context = context,
          label = "Deny",
          kind = "deny",
          threadPath = threadPath,
          requestId = requestId,
          tag = tag,
          notificationId = notificationId
        )
      )
      return true
    }

    if (phase == "waiting_for_input") {
      val rawPayload = data[KEY_INPUT_PAYLOAD] ?: return false
      val payload = parsePayload(rawPayload) ?: return false
      val questionBody = if (payload.questions.size == 1) {
        payload.questions.first().question
      } else {
        payload.questions.mapIndexed { idx, q -> "${idx + 1}. ${q.question}" }.joinToString("\n")
      }
      val displayBody = questionBody.ifBlank { body }
      builder.setContentText(displayBody)
      builder.setStyle(NotificationCompat.BigTextStyle().bigText(displayBody))
      if (isDirectInlineCandidate(payload)) {
        val question = payload.questions.first()
        question.options.forEachIndexed { index, option ->
          builder.addAction(
            buildBroadcastAction(
              context = context,
              label = inlineButtonLabel(option),
              kind = "user_input",
              threadPath = threadPath,
              requestId = payload.requestId,
              questionId = question.id,
              answerValue = option.value,
              tag = tag,
              notificationId = notificationId,
              salt = index
            )
          )
        }
      } else {
        val sheetIntent = Intent(context, AgentQuickAnswerActivity::class.java)
          .putExtra(EXTRA_THREAD_PATH, threadPath)
          .putExtra(EXTRA_THREAD_TITLE, title)
          .putExtra(EXTRA_PROJECT, project)
          .putExtra(EXTRA_INPUT_PAYLOAD, rawPayload)
          .putExtra(EXTRA_NOTIFICATION_TAG, tag)
          .putExtra(EXTRA_NOTIFICATION_ID, notificationId)
          .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TOP)
        val pending = PendingIntent.getActivity(
          context,
          ("sheet:$tag:$notificationId:${payload.requestId}").hashCode(),
          sheetIntent,
          PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )
        builder.addAction(
          NotificationCompat.Action.Builder(0, "Quick popup", pending)
            .setShowsUserInterface(true)
            .build()
        )
      }
      return true
    }

    return false
  }

  private fun buildBroadcastAction(
    context: Context,
    label: String,
    kind: String,
    threadPath: String,
    requestId: String,
    questionId: String? = null,
    answerValue: String? = null,
    tag: String,
    notificationId: Int,
    salt: Int = 0
  ): NotificationCompat.Action {
    val intent = Intent(context, AgentQuickActionReceiver::class.java)
      .putExtra(EXTRA_KIND, kind)
      .putExtra(EXTRA_THREAD_PATH, threadPath)
      .putExtra(EXTRA_REQUEST_ID, requestId)
      .putExtra(EXTRA_NOTIFICATION_TAG, tag)
      .putExtra(EXTRA_NOTIFICATION_ID, notificationId)
    if (questionId != null) intent.putExtra(EXTRA_QUESTION_ID, questionId)
    if (answerValue != null) intent.putExtra(EXTRA_ANSWER_VALUE, answerValue)
    val flags = if (Build.VERSION.SDK_INT >= 23) {
      PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
    } else {
      PendingIntent.FLAG_UPDATE_CURRENT
    }
    val pending = PendingIntent.getBroadcast(
      context,
      ("quick:$kind:$tag:$notificationId:$requestId:$salt").hashCode(),
      intent,
      flags
    )
    return NotificationCompat.Action.Builder(0, label, pending)
      .setShowsUserInterface(false)
      .build()
  }

  fun handleBroadcast(context: Context, intent: Intent) {
    val kind = intent.getStringExtra(EXTRA_KIND)?.takeIf { it.isNotBlank() } ?: return
    val threadPath = intent.getStringExtra(EXTRA_THREAD_PATH)
      ?.takeIf { it.startsWith("/threads/") }
      ?: return
    val requestId = intent.getStringExtra(EXTRA_REQUEST_ID)?.takeIf { it.isNotBlank() } ?: return
    val payloadJson = when (kind) {
      "approve", "deny" -> JSONObject().put("requestId", requestId).toString()
      "user_input" -> {
        val questionId = intent.getStringExtra(EXTRA_QUESTION_ID)?.takeIf { it.isNotBlank() } ?: return
        val answerValue = intent.getStringExtra(EXTRA_ANSWER_VALUE) ?: return
        JSONObject()
          .put("requestId", requestId)
          .put("answers", JSONObject().put(questionId, answerValue))
          .toString()
      }
      else -> return
    }
    AgentActionQueue.enqueue(context, kind, threadPath, payloadJson)
    val tag = intent.getStringExtra(EXTRA_NOTIFICATION_TAG)
    val notificationId = intent.getIntExtra(EXTRA_NOTIFICATION_ID, 0)
    if (tag != null && tag != AgentNotifications.ACTIVITY_TAG) {
      context.getSystemService(NotificationManager::class.java).cancel(tag, notificationId)
    }
  }
}
