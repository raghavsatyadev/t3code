package expo.modules.t3agentnotifications

import android.app.NotificationManager
import android.app.PendingIntent
import android.content.Context
import android.os.Build
import androidx.core.app.NotificationCompat
import org.json.JSONArray

internal data class GroupedActivityThread(
  val path: String,
  val title: String,
  val project: String,
  val status: String,
  val phase: String,
  val detail: String,
  val progressDone: Int?,
  val progressTotal: Int?
) {
  fun toSingleThreadData(active: Boolean, updatedAt: String): Map<String, String> = buildMap {
    put("active", active.toString())
    put("activity_phase", phase)
    put("activity_active_count", if (active) "1" else "0")
    put("activity_path", path)
    put("activity_line_0", "$status\t$title\t$project")
    if (detail.isNotBlank() && detail != status) put("activity_detail", detail)
    if (progressDone != null && progressTotal != null && progressTotal > 0) {
      put("activity_progress_done", progressDone.toString())
      put("activity_progress_total", progressTotal.toString())
    }
    put("updated_at", updatedAt)
  }
}

/**
 * WhatsApp-style Android notification grouping for multiple active threads:
 * posts each additional thread as its own clean single-thread card (with its own
 * title, project subText, and 3-state ProgressStyle bar) under a shared group
 * key plus a collapsible group summary.
 */
internal object AgentActivityGrouping {
  const val ACTIVITY_GROUP = "t3-agent-activity-group"
  const val THREAD_TAG_PREFIX = "t3-agent-activity-thread:"
  const val SUMMARY_TAG = "t3-agent-activity-summary"

  private fun cap(count: Int): String = if (count > 9) "9+" else count.toString()

  /**
   * Builds a multi-session summary payload for the promoted Now Bar / Live Update pill
   * showing working, waiting, and needs-input counts plus which thread needs input.
   */
  fun buildSummaryPillData(
    threads: List<GroupedActivityThread>,
    active: Boolean,
    updatedAt: String,
    activeCountOverride: Int? = null,
    attentionCountOverride: Int? = null
  ): Map<String, String> {
    val inputThreads = threads.filter {
      it.phase == "waiting_for_approval" || it.phase == "waiting_for_input"
    }
    val workingCount = threads.count { it.phase == "running" || it.phase == "starting" }
    val waitingCount = threads.count { it.phase == "waiting" || it.phase == "stale" }
    val attentionCount = attentionCountOverride ?: inputThreads.size
    val totalActive = activeCountOverride ?: threads.size
    val lead = inputThreads.firstOrNull() ?: threads.first()

    val titleParts = buildList {
      if (attentionCount > 0) {
        add(if (attentionCount == 1) "1 needs input" else "$attentionCount need input")
      }
      if (workingCount > 0) add("$workingCount working")
      if (waitingCount > 0) add("$waitingCount waiting")
    }
    val summaryTitle = titleParts.joinToString(" · ").ifEmpty { "$totalActive active" }

    val detail = if (inputThreads.isNotEmpty()) {
      "Needs input: " + inputThreads.joinToString(", ") { it.title }
    } else {
      threads.joinToString("\n") { "${it.status}: ${it.title}" }
    }.take(240)

    val chip = when {
      attentionCount > 0 && workingCount > 0 -> "${cap(attentionCount)}! ${cap(workingCount)}W"
      attentionCount > 0 && waitingCount > 0 -> "${cap(attentionCount)}! ${cap(waitingCount)}w"
      attentionCount > 0 -> "${cap(attentionCount)} need"
      workingCount > 0 && waitingCount > 0 -> "${cap(workingCount)}W ${cap(waitingCount)}w"
      workingCount > 0 -> "${cap(workingCount)} live"
      waitingCount > 0 -> "${cap(waitingCount)} wait"
      else -> "${cap(totalActive)} live"
    }.take(7)

    return buildMap {
      put("active", active.toString())
      put("activity_summary", "true")
      put("activity_phase", lead.phase)
      put("activity_active_count", totalActive.toString())
      put("activity_attention_count", attentionCount.toString())
      put("activity_path", lead.path)
      put("activity_chip", chip)
      put("activity_line_0", "${lead.status}\t$summaryTitle\t$totalActive sessions")
      put("activity_detail", detail)
      put("updated_at", updatedAt)
    }
  }

  fun parseThreads(raw: String?): List<GroupedActivityThread> {
    if (raw.isNullOrBlank()) return emptyList()
    return try {
      val array = JSONArray(raw)
      buildList(array.length()) {
        for (i in 0 until array.length()) {
          val obj = array.optJSONObject(i) ?: continue
          val path = obj.optString("path").takeIf { it.startsWith("/threads/") } ?: continue
          val title = obj.optString("title").trim().take(120)
          if (title.isEmpty()) continue
          val project = obj.optString("project").trim().take(120)
          val status = obj.optString("status").trim().take(40).ifEmpty { "Working" }
          val phase = obj.optString("phase").trim().ifEmpty { "running" }
          val detail = obj.optString("detail").trim().take(160)
          val done = if (obj.has("progressDone") && !obj.isNull("progressDone")) {
            obj.optInt("progressDone", -1).takeIf { it >= 0 }
          } else {
            null
          }
          val total = if (obj.has("progressTotal") && !obj.isNull("progressTotal")) {
            obj.optInt("progressTotal", -1).takeIf { it > 0 }
          } else {
            null
          }
          add(
            GroupedActivityThread(
              path = path,
              title = title,
              project = project,
              status = status,
              phase = phase,
              detail = detail,
              progressDone = done,
              progressTotal = total
            )
          )
        }
      }
    } catch (_: Exception) {
      emptyList()
    }
  }

  fun syncSecondaryThreads(
    context: Context,
    manager: NotificationManager,
    channelId: String,
    threads: List<GroupedActivityThread>,
    active: Boolean,
    updatedAt: String,
    remainingMs: Long,
    openIntentForPath: (String, Int) -> PendingIntent?
  ) {
    if (threads.size <= 1) {
      cancelSecondaryThreads(manager)
      return
    }
    val secondary = threads.drop(1)
    val keepTags = secondary.map { "$THREAD_TAG_PREFIX${it.path}" }.toSet()
    manager.activeNotifications
      .filter { it.tag?.startsWith(THREAD_TAG_PREFIX) == true && it.tag !in keepTags }
      .forEach { manager.cancel(it.tag, it.id) }

    val ongoing = active || Build.VERSION.SDK_INT >= 36
    secondary.forEachIndexed { idx, thread ->
      val singleData = thread.toSingleThreadData(active = active, updatedAt = updatedAt)
      val presentation = ActivityPresentation(singleData, active)
      val tag = "$THREAD_TAG_PREFIX${thread.path}"
      val builder = NotificationCompat.Builder(context, channelId)
        .setSmallIcon(R.drawable.agent_activity_mark)
        .setVisibility(NotificationCompat.VISIBILITY_PRIVATE)
        .setOngoing(ongoing)
        .setAutoCancel(false)
        .setOnlyAlertOnce(true)
        .setSilent(true)
        .setTimeoutAfter(remainingMs)
        .setColorized(false)
        .setGroup(ACTIVITY_GROUP)
        .setSortKey("%02d".format(idx + 1))
        .setContentIntent(openIntentForPath(thread.path, tag.hashCode()))
      presentation.applyTo(builder, context)
      manager.notify(tag, 0, builder.build())
    }

    if (secondary.size <= 1) {
      manager.cancel(SUMMARY_TAG, 0)
      return
    }
    val inbox = NotificationCompat.InboxStyle()
    secondary.forEach { thread ->
      inbox.addLine("${thread.status} · ${thread.title}")
    }
    val summary = NotificationCompat.Builder(context, channelId)
      .setSmallIcon(R.drawable.agent_activity_mark)
      .setVisibility(NotificationCompat.VISIBILITY_PRIVATE)
      .setContentTitle("${secondary.size} other active threads")
      .setContentText(secondary.joinToString(", ") { it.title }.take(140))
      .setStyle(inbox)
      .setOngoing(ongoing)
      .setAutoCancel(false)
      .setSilent(true)
      .setGroup(ACTIVITY_GROUP)
      .setGroupSummary(true)
      .setTimeoutAfter(remainingMs)
      .setContentIntent(openIntentForPath(secondary.first().path, SUMMARY_TAG.hashCode()))
      .build()
    manager.notify(SUMMARY_TAG, 0, summary)
  }

  fun cancelSecondaryThreads(manager: NotificationManager) {
    manager.activeNotifications
      .filter { it.tag == SUMMARY_TAG || it.tag?.startsWith(THREAD_TAG_PREFIX) == true }
      .forEach { manager.cancel(it.tag, it.id) }
  }
}
