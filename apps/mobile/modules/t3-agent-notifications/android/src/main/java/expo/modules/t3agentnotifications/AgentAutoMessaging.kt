package expo.modules.t3agentnotifications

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
 * reply, and Mark as Read) to single-thread agent alerts.
 */
object AgentAutoMessaging {
  const val EXTRA_VOICE_REPLY = "t3_auto_voice_reply"
  const val EXTRA_THREAD_PATH = "t3_thread_path"
  const val EXTRA_THREAD_TITLE = "t3_thread_title"
  const val EXTRA_NOTIFICATION_TAG = "t3_notification_tag"
  const val EXTRA_NOTIFICATION_ID = "t3_notification_id"
  const val EXTRA_CHANNEL_ID = "t3_channel_id"

  fun applyToAlert(
    context: Context,
    builder: NotificationCompat.Builder,
    channelId: String,
    tag: String,
    notificationId: Int,
    threadPath: String,
    title: String,
    body: String,
    timestamp: Long
  ) {
    val user = Person.Builder().setName("You").build()
    val agentIcon = appAvatarIcon(context)
    val agent = Person.Builder()
      .setName(title.ifBlank { "T3 Code" })
      .apply { if (agentIcon != null) setIcon(agentIcon) }
      .build()
    val style = NotificationCompat.MessagingStyle(user)
      .addMessage(body, timestamp, agent)
    builder.setStyle(style)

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
      val user = Person.Builder().setName("You").build()
      val confirmed = NotificationCompat.Builder(context, channelId)
        .setSmallIcon(R.drawable.agent_activity_mark)
        .setContentTitle(title)
        .setContentText(reply)
        .setStyle(
          NotificationCompat.MessagingStyle(user)
            .addMessage(reply, now, user)
        )
        .setSilent(true)
        .setAutoCancel(true)
        .build()
      context.getSystemService(NotificationManager::class.java)
        .notify(tag, notificationId, confirmed)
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
