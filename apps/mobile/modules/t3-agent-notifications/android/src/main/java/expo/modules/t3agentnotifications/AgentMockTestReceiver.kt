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
        "request_id" to "mock-req-approval",
        "alert_id" to "mock-approval-$now",
        "alert_group" to "mock-env/mock-thread",
        "alert_title" to "T3 Code Android Auto Support",
        "alert_body" to "Approval needed: Run adb install on Samsung S25 Ultra?",
        "alert_path" to "/threads/mock-env/mock-thread",
        "updated_at" to now.toString()
      )
      "input_yesno" -> mapOf(
        "active" to "true",
        "activity_phase" to "waiting_for_input",
        "activity_active_count" to "1",
        "activity_attention_count" to "1",
        "activity_path" to "/threads/mock-env/mock-thread",
        "activity_line_0" to "Input\tT3 Code Android Auto Support\tCurrentProjects",
        "activity_detail" to "Install the new preview build on Samsung S25 Ultra now?",
        "input_payload" to """{"requestId":"mock-req-yesno","questions":[{"id":"q1","header":"Confirm","question":"Install the new preview build on Samsung S25 Ultra now?","options":[{"label":"Yes","description":"","value":"Yes"},{"label":"No","description":"","value":"No"}],"multiSelect":false,"allowCustomAnswer":false}]}""",
        "alert_id" to "mock-yesno-$now",
        "alert_group" to "mock-env/mock-thread",
        "alert_title" to "T3 Code Android Auto Support",
        "alert_body" to "Install the new preview build on Samsung S25 Ultra now?",
        "alert_path" to "/threads/mock-env/mock-thread",
        "updated_at" to now.toString()
      )
      "input_long" -> mapOf(
        "active" to "true",
        "activity_phase" to "waiting_for_input",
        "activity_active_count" to "1",
        "activity_attention_count" to "1",
        "activity_path" to "/threads/mock-env/mock-thread",
        "activity_line_0" to "Input\tT3 Code Android Auto Support\tCurrentProjects",
        "activity_detail" to "Which rollout strategy should we use for the release build?",
        "input_payload" to """{"requestId":"mock-req-long","questions":[{"id":"q1","header":"Rollout Strategy","question":"Which rollout strategy should we use for the next preview build on your devices?","options":[{"label":"Side-by-side Preview APK (Recommended)","description":"Installs com.t3tools.t3code.preview alongside the official Play Store app without touching its data.","value":"preview"},{"label":"Local Debug Metro Build","description":"Faster JS reload over USB/Wi-Fi, but requires the dev bundler running on Rocky-PC.","value":"debug"},{"label":"Wait until all tests finish","description":"Hold off installation until both Robolectric and Android Auto DHU checks pass.","value":"wait"}],"multiSelect":false,"allowCustomAnswer":true}]}""",
        "alert_id" to "mock-long-$now",
        "alert_group" to "mock-env/mock-thread",
        "alert_title" to "T3 Code Android Auto Support",
        "alert_body" to "Which rollout strategy should we use for the next preview build on your devices?",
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
