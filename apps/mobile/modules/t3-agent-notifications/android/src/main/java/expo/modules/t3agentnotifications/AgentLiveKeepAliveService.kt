package expo.modules.t3agentnotifications

import android.app.Notification
import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.os.Build
import android.os.IBinder

/**
 * Keeps the T3 Connect WebSocket alive while an agent thread is actively running
 * so Samsung Freecess / Android background restrictions do not freeze step updates
 * or completion alerts. Detaches and stops immediately when work finishes.
 */
class AgentLiveKeepAliveService : Service() {
  override fun onBind(intent: Intent?): IBinder? = null

  override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
    val notification = currentNotification
    if (intent?.action == ACTION_STOP || notification == null) {
      stopForegroundCompat()
      stopSelf()
      return START_NOT_STICKY
    }
    try {
      if (Build.VERSION.SDK_INT >= 29) {
        startForeground(
          FOREGROUND_ID,
          notification,
          ServiceInfo.FOREGROUND_SERVICE_TYPE_DATA_SYNC
        )
      } else {
        startForeground(FOREGROUND_ID, notification)
      }
    } catch (_: Exception) {
      stopSelf()
    }
    return START_NOT_STICKY
  }

  override fun onDestroy() {
    stopForegroundCompat()
    super.onDestroy()
  }

  private fun stopForegroundCompat() {
    if (Build.VERSION.SDK_INT >= 24) {
      stopForeground(STOP_FOREGROUND_REMOVE)
    } else {
      @Suppress("DEPRECATION")
      stopForeground(true)
    }
  }

  companion object {
    const val FOREGROUND_ID = 73001
    private const val ACTION_START = "expo.modules.t3agentnotifications.KEEP_ALIVE_START"
    private const val ACTION_STOP = "expo.modules.t3agentnotifications.KEEP_ALIVE_STOP"

    @Volatile
    private var currentNotification: Notification? = null

    fun startOrUpdate(context: Context, notification: Notification): Boolean {
      currentNotification = notification
      val intent = Intent(context, AgentLiveKeepAliveService::class.java).setAction(ACTION_START)
      return try {
        if (Build.VERSION.SDK_INT >= 26) {
          context.startForegroundService(intent)
        } else {
          context.startService(intent)
        }
        true
      } catch (_: Exception) {
        false
      }
    }

    fun stop(context: Context) {
      currentNotification = null
      try {
        context.stopService(Intent(context, AgentLiveKeepAliveService::class.java))
      } catch (_: Exception) {
        // Service not running.
      }
    }
  }
}
