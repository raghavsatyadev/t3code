package expo.modules.t3agentnotifications

import android.app.NotificationChannel
import android.app.Notification
import android.app.AlarmManager
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.SharedPreferences
import android.net.Uri
import android.os.Build
import androidx.core.app.NotificationCompat
import androidx.core.app.NotificationManagerCompat
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.ProcessLifecycleOwner
import com.google.firebase.messaging.RemoteMessage
import expo.modules.notifications.service.ExpoFirebaseMessagingService
import java.security.MessageDigest
import org.json.JSONArray

class AgentMessagingService : ExpoFirebaseMessagingService() {
  override fun onMessageReceived(remoteMessage: RemoteMessage) {
    if (remoteMessage.data["t3_kind"] == "agent_activity") {
      AgentNotifications.receive(this, remoteMessage.data)
    } else {
      super.onMessageReceived(remoteMessage)
    }
  }
}

class AgentActivityDismissReceiver : BroadcastReceiver() {
  override fun onReceive(context: Context, intent: Intent) {
    AgentNotifications.dismiss(context)
  }
}

class AgentActivityExpiryReceiver : BroadcastReceiver() {
  override fun onReceive(context: Context, intent: Intent) {
    AgentNotifications.expire(context)
  }
}

/** Handles data pushes natively so delivery does not depend on a running JS bridge. */
object AgentNotifications {
  private const val STORE = "t3-agent-notifications"
  private const val LEGACY_ACTIVITY_CHANNEL = "agent-activity"
  private const val ACTIVITY_CHANNEL = "agent-live-progress"
  private const val ALERT_CHANNEL = "agent-alerts"
  private const val QUESTION_CHANNEL = "agent-questions"
  internal const val ACTIVITY_TAG = "t3-agent-activity"
  private const val ALERT_TAG = "t3-agent-alert"
  private const val ALERT_THREAD_TAG = "$ALERT_TAG-thread:"
  private const val ACTIVITY_ID = 73001
  private const val MAX_MESSAGE_AGE_MS = 10 * 60 * 1000L
  private const val RUNNING_LIFETIME_MS = 2 * 60 * 60 * 1000L
  private const val MAX_LIFETIME_MS = 24 * 60 * 60 * 1000L

  @Synchronized
  fun configure(
    context: Context,
    deviceId: String,
    userId: String,
    scheme: String,
    ongoingEnabled: Boolean
  ) {
    val prefs = context.getSharedPreferences(STORE, Context.MODE_PRIVATE)
    // JS identity is empty on a cold start. Compare the durable identity here
    // so reopening preserves cards, dismissal and replay history for this user.
    if (prefs.getString("userId", null) != userId ||
      prefs.getString("deviceId", null) != deviceId
    ) {
      clear(context)
    }
    val wasEnabled = prefs.getBoolean("ongoing", false)
    prefs.edit().putString(
      "deviceId",
      deviceId
    ).putString("userId", userId).putString("scheme", scheme)
      .putBoolean("enabled", true).putBoolean("ongoing", ongoingEnabled).apply()
    if (ongoingEnabled && !wasEnabled) prefs.edit().putBoolean("dismissed", false).apply()
    if (!ongoingEnabled) cancelActivity(context)
    channels(context)
  }

  @Synchronized
  fun clear(context: Context) {
    cancelActivity(context)
    CarThreadStore.clear(context)
    AgentAutoMessaging.clearConversations(context)
    context.getSharedPreferences(STORE, Context.MODE_PRIVATE).edit().clear().apply()
    val manager = manager(context)
    manager.activeNotifications.filter {
      it.tag == ACTIVITY_TAG || it.tag == ALERT_TAG ||
        it.tag?.startsWith(ALERT_THREAD_TAG) == true ||
        it.tag?.startsWith("$ALERT_TAG-summary:") == true
    }
      .forEach { manager.cancel(it.tag, it.id) }
  }

  @Volatile private var threadOnScreen: String? = null

  fun setThreadOnScreen(path: String?) {
    threadOnScreen = path
  }

  @Synchronized
  fun dismiss(context: Context) {
    context.getSharedPreferences(
      STORE,
      Context.MODE_PRIVATE
    ).edit().putBoolean("dismissed", true).apply()
    cancelActivity(context)
  }

  /** Opening the app undoes a dismissal while work is still active; finished cards stay dismissed. */
  @Synchronized
  fun rearmActivity(context: Context): Boolean {
    val prefs = context.getSharedPreferences(STORE, Context.MODE_PRIVATE)
    if (!prefs.getBoolean("dismissed", false) || !prefs.getBoolean("lastActive", false)) {
      return false
    }
    prefs.edit().putBoolean("dismissed", false).apply()
    return true
  }

  @Synchronized
  fun expire(context: Context, now: Long = System.currentTimeMillis()) {
    val expiresAt = context.getSharedPreferences(
      STORE,
      Context.MODE_PRIVATE
    ).getLong("expiresAt", 0)
    // An already-dispatched alarm must not remove a newer run's card.
    if (expiresAt > 0 && expiresAt <= now) cancelActivity(context)
  }

  @Synchronized
  fun receive(context: Context, data: Map<String, String>) {
    val prefs = context.getSharedPreferences(STORE, Context.MODE_PRIVATE)
    val updatedAt = data["updated_at"]?.toLongOrNull() ?: return
    val deviceId = prefs.getString("deviceId", null)
    val userId = prefs.getString("userId", null)
    val registered = prefs.getBoolean("enabled", false) &&
      deviceId != null && userId != null &&
      data["device_id"] == deviceId &&
      data["user_hash"] == userHash(userId, deviceId)
    val fresh = System.currentTimeMillis() - updatedAt in -MAX_MESSAGE_AGE_MS..MAX_MESSAGE_AGE_MS
    if (registered && fresh && NotificationManagerCompat.from(context).areNotificationsEnabled()) {
      channels(context)
      CarThreadStore.updateFromPush(context, data, updatedAt)
      val scheme = prefs.getString("scheme", "t3code") ?: "t3code"
      val alerted = showAlert(context, prefs, scheme, data)
      updateActivity(context, prefs, data, updatedAt, alerted)
    }
  }

  // The relay sends this hash instead of the account id, which FCM would see.
  private fun userHash(userId: String, deviceId: String): String =
    MessageDigest.getInstance("SHA-256").digest("$userId:$deviceId".toByteArray())
      .joinToString("") { "%02x".format(it) }

  private fun isAppInForeground(): Boolean =
    ProcessLifecycleOwner.get().lifecycle.currentState.isAtLeast(Lifecycle.State.RESUMED)

  private fun showAlert(
    context: Context,
    prefs: SharedPreferences,
    scheme: String,
    data: Map<String, String>
  ): Boolean {
    // Queue retries carry the same alert id. Keep a bounded history even when
    // notification A is retried after notification B has already arrived.
    val alertId = data["alert_id"]
    val seen = prefs.getString("seenAlertsOrdered", null)?.split('\n')
      ?: prefs.getStringSet("seenAlerts", emptySet()).orEmpty().toList()
    if (alertId != null && alertId !in seen) {
      // Consume suppressed alerts so retries cannot resurface them later.
      val resumed = isAppInForeground()
      val visibleThread = threadOnScreen
      val onScreen = resumed && visibleThread != null && data["alert_path"] == visibleThread
      val current = advanceThreadAlert(prefs, data)
      val channelId = if (resumed) ACTIVITY_CHANNEL else alertChannelFor(data)
      if (!onScreen && current) {
        postAlert(context, scheme, data, alertId)
      }
      prefs.edit().remove("seenAlerts").putString(
        "seenAlertsOrdered",
        (seen.takeLast(63) + alertId).joinToString("\n")
      ).apply()
      // Android drops posts to a blocked channel, so that alert shows nothing.
      return !onScreen && current && (
        Build.VERSION.SDK_INT < 26 ||
          manager(context).getNotificationChannel(channelId)?.importance !=
          NotificationManager.IMPORTANCE_NONE
        )
    }
    return false
  }

  private fun postAlert(
    context: Context,
    scheme: String,
    data: Map<String, String>,
    alertId: String
  ) {
    val title = data["alert_title"].orEmpty().take(120)
    // Grouped alerts list up to five 120-character thread titles.
    val body = data["alert_body"].orEmpty().take(608)
    val threadGroup = data["alert_group"]?.takeIf { it.isNotBlank() }
    // alert_id is unique per turn; keying on the thread makes its next alert replace this one.
    // The tag carries the whole group, since distinct groups can share a String hash.
    val tag = threadGroup?.let { "$ALERT_THREAD_TAG$it" } ?: ALERT_TAG
    val id = if (threadGroup != null) 0 else alertId.hashCode()
    val group = threadGroup ?: ALERT_TAG
    val threadPath = data["alert_path"]?.takeIf { it.startsWith("/threads/") }
    val project = activityRows(data).firstOrNull()?.project.orEmpty()
    val silent = isAppInForeground()
    val channelId = if (silent) ACTIVITY_CHANNEL else alertChannelFor(data)
    val builder = base(context, channelId)
      .setContentTitle(title).setContentText(body)
      .setAutoCancel(true)
      .setGroup(group)
      .setContentIntent(
        contentIntent(context, scheme, data["alert_path"], (threadGroup ?: alertId).hashCode()),
      )
    if (silent) {
      builder.setSilent(true).setOnlyAlertOnce(true)
    }
    val appliedQuickInput = threadPath != null && AgentQuickInput.applyToAlert(
      context = context,
      builder = builder,
      tag = tag,
      notificationId = id,
      threadPath = threadPath,
      title = title,
      project = project,
      body = body,
      data = data,
    )
    if (!appliedQuickInput) {
      if (threadGroup != null && threadPath != null) {
        val timestamp = data["updated_at"]?.toLongOrNull() ?: System.currentTimeMillis()
        AgentAutoMessaging.applyToAlert(
          context = context,
          builder = builder,
          channelId = channelId,
          tag = tag,
          notificationId = id,
          threadPath = threadPath,
          title = title,
          body = body,
          timestamp = timestamp,
          openIntent = openIntent(context, scheme, threadPath),
        )
      } else {
        builder.setStyle(NotificationCompat.BigTextStyle().bigText(body))
      }
    }
    manager(context).notify(tag, id, builder.build())
    postGroupSummary(context, scheme, group, channelId, data)
  }

  /** A thread that is working again makes its older alert out of date. */
  private fun clearRunningThreadAlerts(context: Context, data: Map<String, String>) {
    val running = AgentActivityGrouping.parseThreads(data["activity_threads"])
      .filter { it.phase == "running" || it.phase == "waiting" }.map { it.path }.toMutableSet()
    if (data["activity_phase"] == "running" || data["activity_phase"] == "waiting") {
      data["activity_path"]?.let { running += it }
    }
    // An alert that arrived with this update is newer than the state it describes.
    data["alert_path"]?.let { running -= it }
    val tags = running.map {
      "$ALERT_THREAD_TAG${JSONArray(it.removePrefix("/threads/").split('/'))}"
    }.toSet()
    val manager = manager(context)
    manager.activeNotifications
      .filter { it.tag in tags && !AgentAutoMessaging.endsWithReply(it.notification) }
      .forEach { manager.cancel(it.tag, it.id) }
  }

  // updated_at is when the relay read the thread's current state, so unlike the turn's own
  // time it never moves backward: a push stamped earlier than the thread's last alert is late.
  private fun advanceThreadAlert(prefs: SharedPreferences, data: Map<String, String>): Boolean {
    val group = data["alert_group"]?.takeIf { it.isNotBlank() }
    val at = data["updated_at"]?.toLongOrNull()
    if (group == null || at == null) return true
    val times = prefs.getString("threadAlertTimes", null)?.lines().orEmpty()
      .mapNotNull { line ->
        val parts = line.split('\t', limit = 2)
        parts.getOrNull(1)?.let { key -> parts[0].toLongOrNull()?.let { key to it } }
      }
      .toMap()
    val late = at < (times[group] ?: Long.MIN_VALUE)
    if (!late) {
      val kept = (times - group).entries.toList().takeLast(63).map { "${it.value}\t${it.key}" }
      prefs.edit().putString("threadAlertTimes", (kept + "$at\t$group").joinToString("\n")).apply()
    }
    return !late
  }

  private fun postGroupSummary(
    context: Context,
    scheme: String,
    group: String,
    channelId: String,
    data: Map<String, String>
  ) {
    val children = manager(context).activeNotifications.filter {
      it.tag == ALERT_TAG && it.notification.group == group
    }
    if (children.size <= 1) return
    val style = NotificationCompat.InboxStyle()
    children.forEach {
      style.addLine(it.notification.extras.getCharSequence(android.app.Notification.EXTRA_TEXT))
    }
    val summary = base(context, channelId)
      .setContentTitle(data["alert_title"].orEmpty().take(120))
      .setContentText(data["alert_body"].orEmpty().take(608))
      .setStyle(style)
      .setGroup(group)
      .setGroupSummary(true)
      .setSilent(true)
      .setAutoCancel(true)
      .setContentIntent(contentIntent(context, scheme, data["alert_path"], 0))
      .build()
    manager(context).notify("$ALERT_TAG-summary:$group", 0, summary)
  }

  /**
   * Renders a relay-shaped payload without the registration, freshness and
   * foreground checks, for the showcase capture's staged notifications.
   */
  @Synchronized
  fun showcase(context: Context, scheme: String, data: Map<String, String>) {
    channels(context)
    val prefs = context.getSharedPreferences(STORE, Context.MODE_PRIVATE)
    val alertId = data["alert_id"]
    // Alerts for threads other than the live card's must not disturb that card.
    if (data["alert_only"] == "true") {
      if (alertId != null) postAlert(context, scheme, data, alertId)
      return
    }
    clearRunningThreadAlerts(context, data)
    val active = data["active"] == "true"
    val wasActive = prefs.getBoolean("lastActive", false)
    val prevPath = prefs.getString("lastShowcasePath", null)
    val curPath = data["activity_path"]
    if (active && (!wasActive || (curPath != null && curPath != prevPath))) {
      prefs.edit().putBoolean("dismissed", false).apply()
    }
    prefs.edit().putBoolean("lastActive", active).putString("lastShowcasePath", curPath).apply()
    val hasSteps = (data["activity_progress_total"]?.toIntOrNull() ?: 0) > 0
    val phase = data["activity_phase"]
    val needsUser = phase == "waiting_for_approval" || phase == "waiting_for_input"
    val inlineInteractive = needsUser && !hasSteps && AgentQuickInput.hasInteractiveInput(data)
    val finished = !active && !needsUser
    // Always post finished/failed alerts as normal notifications; reuse the main
    // session notification only for inline questions/approvals without a step bar.
    val postSeparateAlert =
      alertId != null && !inlineInteractive && (needsUser || finished || !hasSteps || active)
    if (postSeparateAlert) {
      postAlert(context, scheme, data, alertId!!)
    }
    if (finished || (prefs.getBoolean("dismissed", false) && !needsUser)) {
      cancelActivity(context)
      return
    }
    val groupedThreads = AgentActivityGrouping.parseThreads(data["activity_threads"])
    val primaryData = if (groupedThreads.size > 1) {
      AgentActivityGrouping.buildSummaryPillData(
        threads = groupedThreads,
        active = active,
        updatedAt = data["updated_at"].orEmpty(),
        activeCountOverride = data["activity_active_count"]?.toIntOrNull(),
        attentionCountOverride = data["activity_attention_count"]?.toIntOrNull(),
      )
    } else {
      data
    }
    // Keep the promoted Live Update card ungrouped so Android 16 / One UI
    // does not collapse its status bar chip under a non-promoted group summary.
    val notification = buildActivityNotification(
      context,
      scheme,
      primaryData,
      active,
      RUNNING_LIFETIME_MS,
      groupKey = null,
      inlineInteractive = inlineInteractive,
    )
    if (active && AgentLiveKeepAliveService.startOrUpdate(context, notification)) {
      manager(context).cancel(ACTIVITY_TAG, ACTIVITY_ID)
    } else {
      AgentLiveKeepAliveService.stop(context)
      manager(context).notify(ACTIVITY_TAG, ACTIVITY_ID, notification)
    }
    AgentActivityGrouping.syncSecondaryThreads(
      context = context,
      manager = manager(context),
      channelId = ACTIVITY_CHANNEL,
      threads = groupedThreads,
      active = active,
      updatedAt = data["updated_at"].orEmpty(),
      remainingMs = RUNNING_LIFETIME_MS,
      openIntentForPath = { path, reqId -> contentIntent(context, scheme, path, reqId) },
    )
  }

  private fun updateActivity(
    context: Context,
    prefs: SharedPreferences,
    data: Map<String, String>,
    updatedAt: Long,
    alerted: Boolean
  ) {
    val terminal = singleTerminal(data)
    // Only a one-row card on the alert's own thread is known to show nothing more
    // than the alert. Grouped alerts and cards with other rows stay visible.
    val covered = terminal?.takeIf { alerted && data["alert_path"] == data["activity_path"] }
    if (covered != null) coverTerminal(prefs, covered, updatedAt)
    if (updatedAt < prefs.getLong("lastUpdate", 0)) {
      // A newer replay of this same finish may already show the card.
      if (isCovered(prefs, prefs.getString("lastTerminal", null))) cancelActivity(context)
      return
    }
    prefs.edit().putLong("lastUpdate", updatedAt).putString("lastTerminal", terminal).apply()
    clearRunningThreadAlerts(context, data)
    val active = data["active"] == "true"
    // Use absolute state expiry: a replay must not extend a finished card or
    // make an abandoned host look active indefinitely. Older relays omit it.
    val expiresAt = data["activity_expires_at"]?.toLongOrNull()
      ?: if (active) updatedAt + RUNNING_LIFETIME_MS else 0L
    val remainingMs = (expiresAt - System.currentTimeMillis()).coerceAtMost(MAX_LIFETIME_MS)
    val wasActive = prefs.getBoolean("lastActive", false)
    prefs.edit().putBoolean("lastActive", active).apply()
    if (remainingMs <= 0 || !prefs.getBoolean("ongoing", false)) {
      cancelActivity(context)
      prefs.edit().putBoolean("dismissed", false).apply()
      return
    }
    // Dismissing a run includes its finished card. A new run, opening the
    // app mid-run, or toggling activity off/on, arms it again; terminal replays stay dismissed.
    if (active && !wasActive) prefs.edit().putBoolean("dismissed", false).apply()
    if (prefs.getBoolean("dismissed", false) || isCovered(prefs, terminal)) {
      cancelActivity(context)
    } else {
      val scheme = prefs.getString("scheme", "t3code") ?: "t3code"
      showActivity(context, scheme, data, active, remainingMs)
    }
  }

  /** Identifies a finished one-thread card by its path, phase and absolute expiry. */
  private fun singleTerminal(data: Map<String, String>): String? {
    val phase = data["activity_phase"]
    val finished = phase == "completed" || phase == "failed"
    val single = data.containsKey("activity_line_0") && !data.containsKey("activity_line_1")
    val expiresAt = data["activity_expires_at"]
    return "${data["activity_path"]}\n$phase\n$expiresAt"
      .takeIf { finished && single && expiresAt != null }
  }

  private fun isCovered(prefs: SharedPreferences, terminal: String?) =
    terminal != null && terminal == prefs.getString("coveredTerminal", null)

  private fun coverTerminal(prefs: SharedPreferences, terminal: String?, updatedAt: Long) {
    if (updatedAt >= prefs.getLong("lastUpdate", 0) ||
      prefs.getString("lastTerminal", null) == terminal
    ) {
      prefs.edit().putString("coveredTerminal", terminal).apply()
    }
  }

  private fun buildActivityNotification(
    context: Context,
    scheme: String,
    data: Map<String, String>,
    active: Boolean,
    remainingMs: Long,
    groupKey: String? = null,
    inlineInteractive: Boolean = false
  ): Notification {
    val dismissIntent = PendingIntent.getBroadcast(
      context,
      ACTIVITY_ID,
      Intent(context, AgentActivityDismissReceiver::class.java),
      PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
    )
    val presentation = ActivityPresentation(data, active)
    val openThread = contentIntent(context, scheme, data["activity_path"], ACTIVITY_ID)
    // Retained results still need Android's ongoing flag to remain promoted.
    val ongoing = active || Build.VERSION.SDK_INT >= 36
    val channelId = if (inlineInteractive) QUESTION_CHANNEL else ACTIVITY_CHANNEL
    val builder = base(context, channelId)
      .setOngoing(ongoing).setAutoCancel(false).setOnlyAlertOnce(true)
      .setSilent(!inlineInteractive)
      .setTimeoutAfter(remainingMs)
      // Live Updates must remain uncolorized to qualify for promotion.
      .setColorized(false)
      // Android otherwise holds back a foreground service's first card for up to 10 seconds.
      .setForegroundServiceBehavior(NotificationCompat.FOREGROUND_SERVICE_IMMEDIATE)
      .setRequestPromotedOngoing(ongoing)
      .setShortCriticalText(if (ongoing) presentation.chip else null)
      .setContentIntent(openThread)
      .setDeleteIntent(dismissIntent)
    if (groupKey != null) {
      builder.setGroup(groupKey).setSortKey("00")
    }
    presentation.applyTo(builder, context)
    if (inlineInteractive) {
      val threadPath = data["activity_path"]?.takeIf { it.startsWith("/threads/") }
      val hero = activityRows(data).firstOrNull()
      if (threadPath != null) {
        AgentQuickInput.applyToAlert(
          context = context,
          builder = builder,
          tag = ACTIVITY_TAG,
          notificationId = ACTIVITY_ID,
          threadPath = threadPath,
          title = hero?.title ?: presentation.summary,
          project = hero?.project.orEmpty(),
          body = data["alert_body"] ?: data["activity_detail"] ?: presentation.summary,
          data = data,
        )
      }
    }
    return builder.build()
  }

  private fun showActivity(
    context: Context,
    scheme: String,
    data: Map<String, String>,
    active: Boolean,
    remainingMs: Long
  ) {
    if (!active) AgentLiveKeepAliveService.stop(context)
    val notification = buildActivityNotification(context, scheme, data, active, remainingMs)
    manager(context).notify(ACTIVITY_TAG, ACTIVITY_ID, notification)
    if (Build.VERSION.SDK_INT < Build.VERSION_CODES.O) {
      // Notification timeouts were added in API 26. One inexact alarm also
      // expires cards on Android 7, including when the app process has exited.
      // No exact-alarm permission, foreground service or periodic work needed.
      val expiresAt = System.currentTimeMillis() + remainingMs
      context.getSharedPreferences(STORE, Context.MODE_PRIVATE).edit()
        .putLong("expiresAt", expiresAt).apply()
      context.getSystemService(
        AlarmManager::class.java
      ).setAndAllowWhileIdle(AlarmManager.RTC_WAKEUP, expiresAt, expiryIntent(context))
    }
  }

  private fun expiryIntent(context: Context): PendingIntent = PendingIntent.getBroadcast(
    context,
    ACTIVITY_ID,
    Intent(context, AgentActivityExpiryReceiver::class.java),
    PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
  )

  private fun cancelActivity(context: Context) {
    AgentLiveKeepAliveService.stop(context)
    val mgr = manager(context)
    mgr.cancel(ACTIVITY_TAG, ACTIVITY_ID)
    mgr.cancel(null, ACTIVITY_ID)
    AgentActivityGrouping.cancelSecondaryThreads(mgr)
    if (Build.VERSION.SDK_INT < Build.VERSION_CODES.O) {
      context.getSystemService(AlarmManager::class.java).cancel(expiryIntent(context))
      context.getSharedPreferences(STORE, Context.MODE_PRIVATE).edit().remove("expiresAt").apply()
    }
  }

  private fun manager(context: Context) = context.getSystemService(NotificationManager::class.java)

  private fun isQuestionNotification(data: Map<String, String>): Boolean {
    val phase = data["activity_phase"]
    return phase == "waiting_for_approval" ||
      phase == "waiting_for_input" ||
      AgentQuickInput.hasInteractiveInput(data)
  }

  private fun alertChannelFor(data: Map<String, String>): String =
    if (isQuestionNotification(data)) QUESTION_CHANNEL else ALERT_CHANNEL

  private fun channels(context: Context) {
    if (Build.VERSION.SDK_INT >= 26) {
      val mgr = manager(context)
      mgr.deleteNotificationChannel(LEGACY_ACTIVITY_CHANNEL)
      mgr.createNotificationChannels(
        listOf(
          NotificationChannel(
            QUESTION_CHANNEL,
            "Questions & approvals",
            NotificationManager.IMPORTANCE_HIGH
          ).apply {
            description = "Questions and approvals waiting for your response"
          },
          // Android 16 Live Updates require at least IMPORTANCE_DEFAULT to promote
          // to status bar chips; silence sound/vibration on the channel instead.
          NotificationChannel(
            ACTIVITY_CHANNEL,
            "Live progress",
            NotificationManager.IMPORTANCE_DEFAULT
          ).apply {
            description = "Ongoing live agent progress and step updates"
            setSound(null, null)
            enableVibration(false)
          },
          NotificationChannel(
            ALERT_CHANNEL,
            "Agent alerts",
            NotificationManager.IMPORTANCE_HIGH
          ).apply {
            description = "Normal notifications when an agent finishes or needs attention"
          },
        )
      )
    }
  }

  private fun base(context: Context, channel: String): NotificationCompat.Builder {
    val highPriority = channel == ALERT_CHANNEL || channel == QUESTION_CHANNEL
    return NotificationCompat.Builder(context, channel)
      .setPriority(
        if (highPriority) {
          NotificationCompat.PRIORITY_HIGH
        } else {
          NotificationCompat.PRIORITY_DEFAULT
        }
      )
      .setDefaults(if (highPriority) Notification.DEFAULT_ALL else 0)
      .setSmallIcon(R.drawable.agent_activity_mark)
      .setVisibility(NotificationCompat.VISIBILITY_PRIVATE)
      .setShowWhen(false)
  }

  private fun openIntent(context: Context, scheme: String, path: String?): Intent? {
    val threadPath = path?.takeIf { it.startsWith("/threads/") }
    val route = threadPath?.takeUnless { it.contains('?') || it.contains('#') } ?: "/"
    val intent = context.packageManager.getLaunchIntentForPackage(context.packageName)
      ?: return null
    return intent.setAction(Intent.ACTION_VIEW).setData(Uri.parse("$scheme:/$route"))
      .addFlags(Intent.FLAG_ACTIVITY_CLEAR_TOP or Intent.FLAG_ACTIVITY_SINGLE_TOP)
  }

  private fun contentIntent(
    context: Context,
    scheme: String,
    path: String?,
    id: Int
  ): PendingIntent? {
    val intent = openIntent(context, scheme, path) ?: return null
    return PendingIntent.getActivity(
      context,
      id,
      intent,
      PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
    )
  }
}
