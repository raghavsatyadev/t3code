package expo.modules.t3agentnotifications

import android.app.NotificationManager
import android.content.ActivityNotFoundException
import android.content.Intent
import android.os.Build
import android.provider.Settings
import expo.modules.kotlin.modules.Module
import expo.modules.kotlin.modules.ModuleDefinition

class T3AgentNotificationsModule : Module() {
  private var unsubscribeActions: (() -> Unit)? = null

  override fun definition() = ModuleDefinition {
    Name("T3AgentNotifications")

    Events("onAgentAction")

    OnCreate {
      unsubscribeActions = AgentActionQueue.addListener { event ->
        sendEvent(
          "onAgentAction",
          mapOf(
            "id" to event.id,
            "kind" to event.kind,
            "threadPath" to event.threadPath,
            "text" to event.text,
            "createdAt" to event.createdAt
          )
        )
      }
    }

    OnDestroy {
      unsubscribeActions?.invoke()
      unsubscribeActions = null
    }

    Function("configure") {
        deviceId: String,
        userId: String,
        scheme: String,
        ongoingEnabled: Boolean
      ->
      appContext.reactContext?.let {
        AgentNotifications.configure(it, deviceId, userId, scheme, ongoingEnabled)
      }
    }

    Function("clear") {
      appContext.reactContext?.let { AgentNotifications.clear(it) }
    }

    Function("showShowcaseActivity") { scheme: String, data: Map<String, String> ->
      appContext.reactContext?.let { AgentNotifications.showcase(it, scheme, data) }
    }

    Function("rearmActivity") {
      appContext.reactContext?.let { AgentNotifications.rearmActivity(it) } ?: false
    }

    Function("setThreadOnScreen") { path: String? ->
      AgentNotifications.setThreadOnScreen(path)
    }

    Function("syncAutoThreads") { threadsJson: String ->
      appContext.reactContext?.let { CarThreadStore.replaceFromJson(it, threadsJson) }
    }

    Function("consumePendingAgentActions") {
      val context = appContext.reactContext ?: return@Function emptyList<Map<String, Any?>>()
      AgentActionQueue.consumePending(context).map { event ->
        mapOf(
          "id" to event.id,
          "kind" to event.kind,
          "threadPath" to event.threadPath,
          "text" to event.text,
          "createdAt" to event.createdAt
        )
      }
    }

    Function("canPostPromotedNotifications") {
      val context = appContext.reactContext ?: return@Function true
      if (Build.VERSION.SDK_INT < 36) {
        true
      } else {
        context.getSystemService(NotificationManager::class.java).canPostPromotedNotifications()
      }
    }

    Function("openLiveUpdateSettings") {
      val context = appContext.reactContext
      if (context == null || Build.VERSION.SDK_INT < 36) {
        false
      } else {
        try {
          context.startActivity(
            Intent(Settings.ACTION_APP_NOTIFICATION_PROMOTION_SETTINGS)
              .putExtra(Settings.EXTRA_APP_PACKAGE, context.packageName)
              .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
          )
          true
        } catch (_: ActivityNotFoundException) {
          try {
            context.startActivity(
              Intent(Settings.ACTION_APP_NOTIFICATION_SETTINGS)
                .putExtra(Settings.EXTRA_APP_PACKAGE, context.packageName)
                .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            )
            true
          } catch (_: ActivityNotFoundException) {
            false
          }
        }
      }
    }
  }
}
