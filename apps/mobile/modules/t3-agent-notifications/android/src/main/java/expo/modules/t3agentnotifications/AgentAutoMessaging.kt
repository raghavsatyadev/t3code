package expo.modules.t3agentnotifications

import android.app.Notification
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.graphics.Bitmap
import android.graphics.Canvas
import android.os.Build
import androidx.core.app.NotificationCompat
import androidx.core.app.Person
import androidx.core.app.RemoteInput
import androidx.core.content.pm.ShortcutInfoCompat
import androidx.core.content.pm.ShortcutManagerCompat
import androidx.core.graphics.drawable.IconCompat

class AgentAutoReplyReceiver : BroadcastReceiver() {
  override fun onReceive(context: Context, intent: Intent) {
    AgentAutoMessaging.handleReply(context, intent)
  }
}

class AgentAutoReadReceiver : BroadcastReceiver() {
  override fun onReceive(context: Context, intent: Intent) {
    AgentAutoMessaging.handleMarkAsRead(context, intent)
  }
}

/**
 * Adds Android Auto hands-free messaging semantics (MessagingStyle, voice RemoteInput
 * reply, and Mark as Read) to single-thread agent alerts, and keeps each thread's
 * recent messages in one conversation.
 */
object AgentAutoMessaging {
  const val EXTRA_VOICE_REPLY = "t3_auto_voice_reply"
  const val EXTRA_THREAD_PATH = "t3_thread_path"
  const val EXTRA_THREAD_TITLE = "t3_thread_title"
  const val EXTRA_NOTIFICATION_TAG = "t3_notification_tag"
  const val EXTRA_NOTIFICATION_ID = "t3_notification_id"
  const val EXTRA_CHANNEL_ID = "t3_channel_id"

  private const val MAX_MESSAGES = 10
  private const val DUPLICATE_WINDOW_MS = 60_000L
  private const val SHORTCUT_PREFIX = "t3-thread:"

  fun applyToAlert(
    context: Context,
    builder: NotificationCompat.Builder,
    channelId: String,
    tag: String,
    notificationId: Int,
    threadPath: String,
    title: String,
    body: String,
    timestamp: Long,
    openIntent: Intent?
  ) {
    val agent = agentPerson(context, title)
    val history = activeHistory(context, tag, notificationId)
    // The relay push and the in-app mirror can both announce the same event.
    val last = history.lastOrNull()
    val repeated = last != null && last.person != null && last.text?.toString() == body &&
      timestamp - last.timestamp in -DUPLICATE_WINDOW_MS..DUPLICATE_WINDOW_MS
    val message = NotificationCompat.MessagingStyle.Message(body, timestamp, agent)
    builder.setStyle(conversation(agent, if (repeated) history else history + message))
      .setCategory(NotificationCompat.CATEGORY_MESSAGE)
    publishConversation(context, threadPath, title, agent, openIntent)?.let {
      builder.setShortcutInfo(it)
    }
    addActions(context, builder, channelId, tag, notificationId, threadPath, title)
  }

  private fun agentPerson(context: Context, title: String): Person {
    val icon = appAvatarIcon(context)
    return Person.Builder()
      .setName(title.ifBlank { "T3 Code" })
      .apply { if (icon != null) setIcon(icon) }
      .build()
  }

  private fun activeNotification(context: Context, tag: String, id: Int): Notification? =
    context.getSystemService(NotificationManager::class.java).activeNotifications
      .firstOrNull { it.tag == tag && it.id == id }?.notification

  private fun activeHistory(
    context: Context,
    tag: String,
    id: Int
  ): List<NotificationCompat.MessagingStyle.Message> =
    activeNotification(context, tag, id)
      ?.let { NotificationCompat.MessagingStyle.extractMessagingStyleFromNotification(it) }
      ?.messages.orEmpty()

  /** True while a conversation waits for the answer to the user's own reply. */
  fun endsWithReply(notification: Notification): Boolean {
    val last = NotificationCompat.MessagingStyle
      .extractMessagingStyleFromNotification(notification)?.messages?.lastOrNull()
    return last != null && last.person == null
  }

  /** Messages without a sender are the user's own, as MessagingStyle defines them. */
  private fun conversation(
    agent: Person,
    messages: List<NotificationCompat.MessagingStyle.Message>
  ): NotificationCompat.MessagingStyle {
    val style = NotificationCompat.MessagingStyle(Person.Builder().setName("You").build())
    messages.takeLast(MAX_MESSAGES).forEach {
      style.addMessage(it.text, it.timestamp, if (it.person == null) null else agent)
    }
    return style
  }

  /** Android groups a notification under Conversations only when it has a long-lived shortcut. */
  private fun publishConversation(
    context: Context,
    threadPath: String,
    title: String,
    agent: Person,
    openIntent: Intent?
  ): ShortcutInfoCompat? {
    if (openIntent == null) return null
    return try {
      val shortcut = ShortcutInfoCompat.Builder(context, SHORTCUT_PREFIX + threadPath)
        .setShortLabel(title.ifBlank { "T3 Code" })
        .setIntent(openIntent)
        .setPerson(agent)
        .setLongLived(true)
        // Keeps the app's own shortcuts ahead of threads and evicts threads first.
        .setRank(100)
        .apply { agent.icon?.let { setIcon(it) } }
        .build()
      shortcut.takeIf { ShortcutManagerCompat.pushDynamicShortcut(context, it) }
    } catch (_: Exception) {
      null
    }
  }

  fun clearConversations(context: Context) {
    try {
      val ids = ShortcutManagerCompat.getShortcuts(
        context,
        ShortcutManagerCompat.FLAG_MATCH_DYNAMIC or ShortcutManagerCompat.FLAG_MATCH_CACHED
      ).map { it.id }.filter { it.startsWith(SHORTCUT_PREFIX) }
      if (ids.isNotEmpty()) ShortcutManagerCompat.removeLongLivedShortcuts(context, ids)
    } catch (_: Exception) {
      // The launcher may be unavailable while the profile is locked.
    }
  }

  private fun addActions(
    context: Context,
    builder: NotificationCompat.Builder,
    channelId: String,
    tag: String,
    notificationId: Int,
    threadPath: String,
    title: String
  ) {
    val replyIntent = Intent(context, AgentAutoReplyReceiver::class.java)
      .putExtra(EXTRA_THREAD_PATH, threadPath)
      .putExtra(EXTRA_THREAD_TITLE, title)
      .putExtra(EXTRA_NOTIFICATION_TAG, tag)
      .putExtra(EXTRA_NOTIFICATION_ID, notificationId)
      .putExtra(EXTRA_CHANNEL_ID, channelId)
    val replyFlags = if (Build.VERSION.SDK_INT >= 31) {
      PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_MUTABLE
    } else {
      PendingIntent.FLAG_UPDATE_CURRENT
    }
    val replyPendingIntent = PendingIntent.getBroadcast(
      context,
      ("reply:$tag:$notificationId").hashCode(),
      replyIntent,
      replyFlags
    )
    val remoteInput = RemoteInput.Builder(EXTRA_VOICE_REPLY)
      .setLabel("Reply to thread")
      .build()
    val replyAction = NotificationCompat.Action.Builder(0, "Reply", replyPendingIntent)
      .addRemoteInput(remoteInput)
      .setSemanticAction(NotificationCompat.Action.SEMANTIC_ACTION_REPLY)
      .setShowsUserInterface(false)
      .build()

    val readIntent = Intent(context, AgentAutoReadReceiver::class.java)
      .putExtra(EXTRA_NOTIFICATION_TAG, tag)
      .putExtra(EXTRA_NOTIFICATION_ID, notificationId)
    val readPendingIntent = PendingIntent.getBroadcast(
      context,
      ("read:$tag:$notificationId").hashCode(),
      readIntent,
      PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
    )
    val readAction = NotificationCompat.Action.Builder(0, "Mark as read", readPendingIntent)
      .setSemanticAction(NotificationCompat.Action.SEMANTIC_ACTION_MARK_AS_READ)
      .setShowsUserInterface(false)
      .build()

    builder.addAction(replyAction).addAction(readAction)
  }

  fun handleReply(context: Context, intent: Intent) {
    val reply = RemoteInput.getResultsFromIntent(intent)
      ?.getCharSequence(EXTRA_VOICE_REPLY)
      ?.toString()
      ?.trim()
      ?.takeIf { it.isNotEmpty() }
      ?: return
    val threadPath = intent.getStringExtra(EXTRA_THREAD_PATH)
      ?.takeIf { it.startsWith("/threads/") }
      ?: return
    val title = intent.getStringExtra(EXTRA_THREAD_TITLE).orEmpty().ifBlank { "T3 Code" }
    val tag = intent.getStringExtra(EXTRA_NOTIFICATION_TAG)
    val notificationId = intent.getIntExtra(EXTRA_NOTIFICATION_ID, 0)
    val channelId = intent.getStringExtra(EXTRA_CHANNEL_ID) ?: "agent-alerts"
    val now = System.currentTimeMillis()

    CarThreadStore.enqueueAction(context, "reply", threadPath, reply, now)

    if (tag != null) {
      val current = activeNotification(context, tag, notificationId)
      val history = activeHistory(context, tag, notificationId)
      val mine = NotificationCompat.MessagingStyle.Message(reply, now, null as Person?)
      val builder = NotificationCompat.Builder(context, channelId)
        .setSmallIcon(R.drawable.agent_activity_mark)
        .setContentTitle(title)
        .setContentText(reply)
        .setStyle(conversation(agentPerson(context, title), history + mine))
        .setCategory(NotificationCompat.CATEGORY_MESSAGE)
        .setShortcutId(SHORTCUT_PREFIX + threadPath)
        .setGroup(current?.group)
        .setContentIntent(current?.contentIntent)
        .setSilent(true)
        .setAutoCancel(true)
      addActions(context, builder, channelId, tag, notificationId, threadPath, title)
      context.getSystemService(NotificationManager::class.java)
        .notify(tag, notificationId, builder.build())
    }
  }

  fun handleMarkAsRead(context: Context, intent: Intent) {
    val tag = intent.getStringExtra(EXTRA_NOTIFICATION_TAG) ?: return
    val notificationId = intent.getIntExtra(EXTRA_NOTIFICATION_ID, 0)
    context.getSystemService(NotificationManager::class.java).cancel(tag, notificationId)
  }

  private fun appAvatarIcon(context: Context): IconCompat? = try {
    val drawable = context.packageManager.getApplicationIcon(context.applicationInfo)
    val size = 96
    val bitmap = Bitmap.createBitmap(size, size, Bitmap.Config.ARGB_8888)
    val canvas = Canvas(bitmap)
    drawable.setBounds(0, 0, size, size)
    drawable.draw(canvas)
    IconCompat.createWithBitmap(bitmap)
  } catch (_: Exception) {
    try {
      IconCompat.createWithResource(context, R.drawable.agent_activity_mark)
    } catch (_: Exception) {
      null
    }
  }
}
