package expo.modules.t3agentnotifications

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent

/**
 * Local ADB test receiver for previewing Android 16+ ProgressStyle Live Updates,
 * segmented task progress, and Android Auto MessagingStyle alerts on device:
 *
 * adb shell am broadcast -a expo.modules.t3agentnotifications.MOCK_TEST \
 *   -n com.t3tools.t3code.preview/expo.modules.t3agentnotifications.AgentMockTestReceiver \
 *   --es mode steps
 */
class AgentMockTestReceiver : BroadcastReceiver() {
  override fun onReceive(context: Context, intent: Intent) {
    val mode = intent.getStringExtra("mode") ?: "steps"
    val now = System.currentTimeMillis()
    val scheme = "t3code-preview"
    if (mode == "clear") {
      AgentNotifications.clear(context)
      return
    }
    val data: Map<String, String> = when (mode) {
      "running" -> mapOf(
        "active" to "true",
        "activity_phase" to "running",
        "activity_active_count" to "1",
        "activity_path" to "/threads/mock-env/mock-thread",
        "activity_line_0" to "Working\tT3 Code Android Auto Support\tCurrentProjects",
        "activity_detail" to "Analyzing Gradle build output",
        "updated_at" to now.toString()
      )
      "steps" -> mapOf(
        "active" to "true",
        "activity_phase" to "running",
        "activity_active_count" to "1",
        "activity_path" to "/threads/mock-env/mock-thread",
        "activity_line_0" to "Working\tT3 Code Android Auto Support\tCurrentProjects",
        "activity_detail" to "Step 2/4 · Running Robolectric tests",
        "activity_progress_done" to "2",
        "activity_progress_total" to "4",
        "updated_at" to now.toString()
      )
      "approval" -> mapOf(
        "active" to "true",
        "activity_phase" to "waiting_for_approval",
        "activity_active_count" to "1",
        "activity_attention_count" to "1",
        "activity_path" to "/threads/mock-env/mock-thread",
        "activity_line_0" to "Approval\tT3 Code Android Auto Support\tCurrentProjects",
        "activity_detail" to "Run adb install on Samsung S25 Ultra?",
        "alert_id" to "mock-approval-$now",
        "alert_group" to "mock-env/mock-thread",
        "alert_title" to "T3 Code Android Auto Support",
        "alert_body" to "Approval needed: Run adb install on Samsung S25 Ultra?",
        "alert_path" to "/threads/mock-env/mock-thread",
        "updated_at" to now.toString()
      )
      else -> mapOf(
        "active" to "false",
        "activity_phase" to "completed",
        "activity_active_count" to "0",
        "activity_path" to "/threads/mock-env/mock-thread",
        "activity_line_0" to "Done\tT3 Code Android Auto Support\tCurrentProjects",
        "activity_detail" to "All 130 tests passed and APK installed",
        "activity_progress_done" to "4",
        "activity_progress_total" to "4",
        "activity_expires_at" to (now + 900_000L).toString(),
        "alert_id" to "mock-done-$now",
        "alert_group" to "mock-env/mock-thread",
        "alert_title" to "T3 Code Android Auto Support",
        "alert_body" to "Finished: All 130 tests passed and APK installed",
        "alert_path" to "/threads/mock-env/mock-thread",
        "updated_at" to now.toString()
      )
    }
    CarThreadStore.updateFromPush(context, data, now)
    AgentNotifications.showcase(context, scheme, data)
  }
}
