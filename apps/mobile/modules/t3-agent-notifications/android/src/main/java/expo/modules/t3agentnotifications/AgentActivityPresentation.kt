package expo.modules.t3agentnotifications

import android.content.Context
import android.graphics.Typeface
import android.os.Build
import android.text.SpannableStringBuilder
import android.text.Spanned
import android.text.style.ForegroundColorSpan
import android.text.style.StyleSpan
import androidx.core.app.NotificationCompat
import androidx.core.content.ContextCompat

internal data class ActivityRow(val status: String, val title: String, val project: String)

internal enum class ActivityPhase(
  val status: String,
  val heading: String,
  val chip: String,
  val action: String,
  val color: Int
) {
  STARTING("Connecting", "Starting", "Working", "Open", R.color.agent_activity_working),
  RUNNING("Working", "Working", "Working", "Open", R.color.agent_activity_working),
  APPROVAL(
    "Approval",
    "Approval needed",
    "Approve",
    "Approve",
    R.color.agent_activity_attention
  ),
  INPUT(
    "Input",
    "Question for you",
    "Answer",
    "Answer",
    R.color.agent_activity_input
  ),
  WAITING(
    "Waiting",
    "Waiting",
    "Waiting",
    "Open",
    R.color.agent_activity_waiting
  ),
  STALE(
    "Waiting",
    "Waiting for an update",
    "Waiting",
    "Open",
    R.color.agent_activity_waiting
  ),
  COMPLETED(
    "Done",
    "Finished",
    "Done",
    "Open",
    R.color.agent_activity_done
  ),
  FAILED(
    "Failed",
    "Failed",
    "Failed",
    "Open",
    R.color.agent_activity_failed
  );

  val needsUser get() = this == APPROVAL || this == INPUT
  val finished get() = this == COMPLETED || this == FAILED

  companion object {
    fun forStatus(status: String) = entries.firstOrNull { it.status == status }
  }
}

/** The relay orders rows and their deep link together; never reorder them in the client. */
internal fun activityRows(data: Map<String, String>) = (0..4).mapNotNull {
  val parts = data["activity_line_$it"]?.split('\t', limit = 3) ?: return@mapNotNull null
  if (parts.size != 3 || parts[1].isBlank()) {
    null
  } else {
    ActivityRow(parts[0].take(40), parts[1].take(120), parts[2].take(120))
  }
}

internal fun activityPhase(data: Map<String, String>, rows: List<ActivityRow>): ActivityPhase? =
  when (data["activity_phase"]?.takeIf { it.isNotBlank() }) {
    "starting" -> ActivityPhase.STARTING
    "running" -> ActivityPhase.RUNNING
    "waiting_for_approval" -> ActivityPhase.APPROVAL
    "waiting_for_input" -> ActivityPhase.INPUT
    "waiting" -> ActivityPhase.WAITING
    "stale" -> ActivityPhase.STALE
    "completed" -> ActivityPhase.COMPLETED
    "failed" -> ActivityPhase.FAILED
    else -> rows.firstOrNull()?.let { ActivityPhase.forStatus(it.status) }
  }

internal data class TaskProgress(
  val done: Int,
  val total: Int,
  val segments: List<Int>
)

internal fun taskProgress(data: Map<String, String>): TaskProgress? {
  val total = data["activity_progress_total"]?.toIntOrNull()?.takeIf { it > 0 } ?: return null
  val done = (data["activity_progress_done"]?.toIntOrNull() ?: 0).coerceIn(0, total)
  val rawSegments = data["activity_progress_segments"]
    ?.split(',')
    ?.mapNotNull { it.trim().toIntOrNull()?.takeIf { weight -> weight > 0 } }
    ?.take(MAX_PROGRESS_SEGMENTS)
    .orEmpty()
  val segments = when {
    rawSegments.isNotEmpty() -> rawSegments
    total <= MAX_PROGRESS_SEGMENTS -> List(total) { 1 }
    else -> listOf(total)
  }
  return TaskProgress(done = done, total = segments.sum(), segments = segments)
}

private const val MAX_PROGRESS_SEGMENTS = 12

internal class ActivityPresentation(data: Map<String, String>, private val active: Boolean) {
  private val rows = activityRows(data)
  private val hero = rows.firstOrNull()
  val phase = activityPhase(data, rows)
  private val detail = data["activity_detail"]?.trim()?.takeIf { it.isNotEmpty() }?.take(240)
  private val isSummaryPill = data["activity_summary"] == "true"
  private val progress = taskProgress(data)
  private val activeCount = data["activity_active_count"]?.toIntOrNull()?.coerceAtLeast(0)
    ?: rows.count { ActivityPhase.forStatus(it.status)?.finished != true }
  private val attentionCount = data["activity_attention_count"]?.toIntOrNull()?.coerceAtLeast(0)
    ?: rows.count { ActivityPhase.forStatus(it.status)?.needsUser == true }
  private val failedCount = rows.count { it.status == ActivityPhase.FAILED.status }
  val threadCount =
    activeCount + rows.count { ActivityPhase.forStatus(it.status)?.finished == true }
  private val singleProject = rows.map { it.project }.distinct().size == 1
  private val legacyBody = (0..4).mapNotNull { data["activity_line_$it"]?.take(300) }
    .takeIf { it.isNotEmpty() }?.joinToString("\n")
    ?: data["activity_body"].orEmpty().take(240)

  val summary = when {
    hero == null -> data["activity_title"]?.takeIf { it.isNotBlank() }?.take(120)
      ?: "Agent activity"
    rows.size == 1 -> hero.title
    attentionCount == 1 -> "1 needs you"
    attentionCount > 1 -> "$attentionCount need you"
    activeCount > 0 && failedCount > 0 -> "$failedCount failed"
    activeCount > 0 -> "$activeCount working"
    failedCount > 0 -> "Finished, $failedCount failed"
    else -> "All finished"
  }

  private fun cap(count: Int): String = if (count > 9) "9+" else count.toString()

  private val explicitChip = data["activity_chip"]?.trim()?.takeIf { it.isNotEmpty() }?.take(7)

  val chip = when {
    !active -> if (phase == ActivityPhase.FAILED) "Failed" else "Done"
    explicitChip != null -> explicitChip
    phase == null -> "Active"
    phase == ActivityPhase.RUNNING && activeCount > 1 -> "${cap(activeCount)} live"
    (phase == ActivityPhase.WAITING || phase == ActivityPhase.STALE) && activeCount > 1 ->
      "${cap(activeCount)} wait"
    else -> phase.chip
  }

  val action = if (active) phase?.action ?: "Open" else null

  fun applyTo(builder: NotificationCompat.Builder, context: Context) {
    val tint = phase?.let { ContextCompat.getColor(context, it.color) }
    if (tint != null) builder.setColor(tint)
    // Tint the summary only when it names an outcome or a request; a plain
    // "3 working" stays neutral so the accent keeps meaning something.
    val tintedSummary = tint != null && rows.size > 1 && phase != ActivityPhase.RUNNING &&
      phase != ActivityPhase.STARTING
    builder.setContentTitle(if (tintedSummary) tinted(summary, tint!!) else summary)
    if (rows.size == 1) {
      hero!!.project.takeIf { it.isNotBlank() }?.let { builder.setSubText(it) }
    } else if (rows.size > 1) {
      builder.setSubText(
        listOfNotNull(
          hero!!.project.takeIf { singleProject && it.isNotBlank() },
          if (activeCount > 0) "$activeCount active" else "$threadCount threads"
        ).joinToString(" · ")
      )
    }
    val body = body(context)
    val lineBreak = body.indexOf('\n')
    val firstLine = if (lineBreak >= 0) body.subSequence(0, lineBreak) else body
    builder.setContentText(firstLine)
    val progressStyle = if (Build.VERSION.SDK_INT >= 36 && rows.size == 1) {
      buildProgressStyle(context, tint)
    } else {
      null
    }
    if (progressStyle != null) {
      builder.setStyle(progressStyle)
    } else {
      builder.setStyle(NotificationCompat.BigTextStyle().bigText(body))
    }
    // Thread update timestamps can change while an approval remains pending.
    // Leave the timer hidden until the payload has a stable phase-entry timestamp.
    builder.setShowWhen(false).setUsesChronometer(false)
  }

  private fun buildProgressStyle(
    context: Context,
    tint: Int?
  ): NotificationCompat.ProgressStyle? {
    val task = progress ?: return null
    val doneColor = ContextCompat.getColor(context, R.color.agent_activity_done)
    val liveColor = tint ?: ContextCompat.getColor(context, R.color.agent_activity_working)
    val remainingColor = ContextCompat.getColor(context, R.color.agent_activity_waiting)
    val hasDiscreteSteps = task.segments.size > 1 && task.segments.all { it == 1 }
    if (!hasDiscreteSteps) {
      val style = NotificationCompat.ProgressStyle()
        .setStyledByProgress(true)
        .setProgress(task.done.coerceIn(0, task.total))
      val segments = task.segments.map { length ->
        NotificationCompat.ProgressStyle.Segment(length).setColor(liveColor)
      }
      return style.setProgressSegments(segments)
    }
    // Scale each discrete step by 2 so the live/ongoing step renders half-filled
    // between completed (green) and remaining (dim track) segments.
    val stepCount = task.segments.size
    val doneSteps = task.done.coerceIn(0, stepCount)
    val hasLiveStep = active && doneSteps < stepCount
    val scaledProgress = if (hasLiveStep) doneSteps * 2 + 1 else doneSteps * 2
    val segments = List(stepCount) { index ->
      val color = when {
        index < doneSteps -> doneColor
        index == doneSteps && hasLiveStep -> liveColor
        else -> remainingColor
      }
      NotificationCompat.ProgressStyle.Segment(2).setColor(color)
    }
    return NotificationCompat.ProgressStyle()
      .setStyledByProgress(true)
      .setProgress(scaledProgress)
      .setProgressSegments(segments)
  }

  private fun body(context: Context): CharSequence = when {
    hero == null -> legacyBody
    rows.size == 1 -> singleThreadBody(context, hero)
    else -> SpannableStringBuilder().apply {
      rows.forEachIndexed { index, row ->
        if (index > 0) append("\n")
        append(statusLine(context, row, row.project.takeUnless { singleProject }.orEmpty()))
      }
    }
  }

  private fun singleThreadBody(context: Context, row: ActivityRow): CharSequence {
    if (isSummaryPill && detail != null) return detail
    val effectivePhase = phase ?: ActivityPhase.forStatus(row.status)
    val label = effectivePhase?.heading ?: row.status
    val color = ContextCompat.getColor(context, effectivePhase?.color ?: R.color.agent_activity_waiting)
    val statusText = tinted(label, color, bold = true)
    if (detail == null) return statusText
    if (detail.startsWith("$label:", ignoreCase = true) || detail.startsWith("$label ", ignoreCase = true)) {
      return detail
    }
    return SpannableStringBuilder().apply {
      append(statusText)
      append(" · ").append(detail)
    }
  }

  private fun statusLine(context: Context, row: ActivityRow, trailing: String): CharSequence =
    SpannableStringBuilder().apply {
      val status = ActivityPhase.forStatus(row.status)
      val color = ContextCompat.getColor(context, status?.color ?: R.color.agent_activity_waiting)
      append(tinted(row.status, color, bold = true))
      append(" ").append(row.title)
      // Promoted cards drop text color, so the separator has to do the work of the dimming.
      if (trailing.isNotBlank()) {
        val start = length
        append(" · ").append(trailing)
        setSpan(
          ForegroundColorSpan(ContextCompat.getColor(context, R.color.agent_activity_waiting)),
          start,
          length,
          Spanned.SPAN_EXCLUSIVE_EXCLUSIVE
        )
      }
    }

  private fun tinted(text: String, color: Int, bold: Boolean = false) =
    SpannableStringBuilder(text).apply {
      setSpan(ForegroundColorSpan(color), 0, length, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
      if (bold) setSpan(StyleSpan(Typeface.BOLD), 0, length, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
    }
}
