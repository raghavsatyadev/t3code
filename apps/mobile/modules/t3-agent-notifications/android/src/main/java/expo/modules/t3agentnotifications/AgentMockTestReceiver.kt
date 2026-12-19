package expo.modules.t3agentnotifications

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import org.json.JSONArray

/**
 * Local ADB test receiver for previewing every notification layout, quick-input
 * popup, grouped card, and Android Auto screen without running a full agent turn:
 *
 * adb shell am broadcast -a expo.modules.t3agentnotifications.MOCK_TEST \
 *   -n com.t3tools.t3code.preview/expo.modules.t3agentnotifications.AgentMockTestReceiver \
 *   --es mode <mode>
 *
 * Modes: working | steps | grouped | approval_inline | approval_steps |
 *        input_yesno_inline | input_yesno_steps | input_long_inline |
 *        input_long_steps | input_multiselect | done_steps | done_auto | clear
 *
 * Three named sessions, run in this order: sessions | sessions_two_done | sessions_restart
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
    val sessions = when (mode) {
      "sessions" -> listOf(LOGIN, NOTES, SEARCH)
      "sessions_two_done" -> listOf(SEARCH)
      "sessions_restart" -> listOf(LOGIN, SEARCH)
      else -> null
    }
    if (sessions != null) {
      if (mode == "sessions_two_done") {
        listOf(LOGIN, NOTES).forEach {
          AgentNotifications.showcase(context, scheme, it.finished(now))
        }
      }
      AgentNotifications.showcase(context, scheme, running(sessions, now))
      return
    }
    val data: Map<String, String> = when (mode) {
      "working", "running" -> mapOf(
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
        "activity_detail" to "Step 3/4 · Running Robolectric tests",
        "activity_progress_done" to "2",
        "activity_progress_total" to "4",
        "updated_at" to now.toString()
      )
      "grouped" -> mapOf(
        "active" to "true",
        "activity_phase" to "running",
        "activity_active_count" to "2",
        "activity_path" to "/threads/mock-env/mock-1",
        "activity_line_0" to "Working\tT3 Code Android Auto Support\tCurrentProjects",
        "activity_line_1" to "Working\tRead-only workspace check\tCurrentProjects",
        "activity_threads" to """[
          {"path":"/threads/mock-env/mock-1","title":"T3 Code Android Auto Support","project":"CurrentProjects","status":"Working","phase":"running","detail":"Building signed APK","progressDone":null,"progressTotal":null},
          {"path":"/threads/mock-env/mock-2","title":"Read-only workspace check","project":"CurrentProjects","status":"Working","phase":"running","detail":"Step 3/6 · Count Kotlin files","progressDone":2,"progressTotal":6}
        ]""",
        "updated_at" to now.toString()
      )
      "approval_inline", "approval" -> mapOf(
        "active" to "true",
        "activity_phase" to "waiting_for_approval",
        "activity_active_count" to "1",
        "activity_attention_count" to "1",
        "activity_path" to "/threads/mock-env/mock-approval",
        "activity_line_0" to "Approval\tDeploy Preview APK\tCurrentProjects",
        "activity_detail" to "Run adb install on Samsung S25 Ultra?",
        "request_id" to "mock-req-approval",
        "alert_id" to "mock-approval-$now",
        "alert_group" to "[\"mock-env\",\"mock-approval\"]",
        "alert_title" to "Deploy Preview APK",
        "alert_body" to "Run adb install on Samsung S25 Ultra?",
        "alert_path" to "/threads/mock-env/mock-approval",
        "updated_at" to now.toString()
      )
      "approval_steps" -> mapOf(
        "active" to "true",
        "activity_phase" to "waiting_for_approval",
        "activity_active_count" to "1",
        "activity_attention_count" to "1",
        "activity_path" to "/threads/mock-env/mock-approval-steps",
        "activity_line_0" to "Approval\tDeploy Preview APK\tCurrentProjects",
        "activity_detail" to "Step 3/4 · Approve adb install",
        "activity_progress_done" to "2",
        "activity_progress_total" to "4",
        "request_id" to "mock-req-approval-steps",
        "alert_id" to "mock-approval-steps-$now",
        "alert_group" to "[\"mock-env\",\"mock-approval-steps\"]",
        "alert_title" to "Deploy Preview APK",
        "alert_body" to "Run adb install on Samsung S25 Ultra?",
        "alert_path" to "/threads/mock-env/mock-approval-steps",
        "updated_at" to now.toString()
      )
      "input_yesno_inline", "input_yesno" -> mapOf(
        "active" to "true",
        "activity_phase" to "waiting_for_input",
        "activity_active_count" to "1",
        "activity_attention_count" to "1",
        "activity_path" to "/threads/mock-env/mock-yesno",
        "activity_line_0" to "Input\tPreview Release Check\tCurrentProjects",
        "activity_detail" to "Install the new preview build on Samsung S25 Ultra now?",
        "input_payload" to """{"requestId":"mock-req-yesno","questions":[{"id":"q1","header":"Confirm","question":"Install the new preview build on Samsung S25 Ultra now?","options":[{"label":"Skip","description":"","value":"Skip"},{"label":"Install now (Recommended)","description":"","value":"Install now (Recommended)"}],"multiSelect":false,"allowCustomAnswer":false}]}""",
        "alert_id" to "mock-yesno-$now",
        "alert_group" to "[\"mock-env\",\"mock-yesno\"]",
        "alert_title" to "Preview Release Check",
        "alert_body" to "Install the new preview build on Samsung S25 Ultra now?",
        "alert_path" to "/threads/mock-env/mock-yesno",
        "updated_at" to now.toString()
      )
      "input_yesno_steps" -> mapOf(
        "active" to "true",
        "activity_phase" to "waiting_for_input",
        "activity_active_count" to "1",
        "activity_attention_count" to "1",
        "activity_path" to "/threads/mock-env/mock-yesno-steps",
        "activity_line_0" to "Input\tPreview Release Check\tCurrentProjects",
        "activity_detail" to "Step 4/6 · Confirm whether to continue",
        "activity_progress_done" to "3",
        "activity_progress_total" to "6",
        "input_payload" to """{"requestId":"mock-req-yesno-steps","questions":[{"id":"q1","header":"Confirm","question":"Continue to step 5?","options":[{"label":"No","description":"","value":"No"},{"label":"Yes (Recommended)","description":"","value":"Yes (Recommended)"}],"multiSelect":false,"allowCustomAnswer":false}]}""",
        "alert_id" to "mock-yesno-steps-$now",
        "alert_group" to "[\"mock-env\",\"mock-yesno-steps\"]",
        "alert_title" to "Preview Release Check",
        "alert_body" to "Continue to step 5?",
        "alert_path" to "/threads/mock-env/mock-yesno-steps",
        "updated_at" to now.toString()
      )
      "input_long_inline", "input_long" -> mapOf(
        "active" to "true",
        "activity_phase" to "waiting_for_input",
        "activity_active_count" to "1",
        "activity_attention_count" to "1",
        "activity_path" to "/threads/mock-env/mock-long",
        "activity_line_0" to "Input\tRollout Strategy\tCurrentProjects",
        "activity_detail" to "Which rollout strategy should we use for the next preview build?",
        "input_payload" to """{"requestId":"mock-req-long","questions":[{"id":"q1","header":"Rollout Strategy","question":"Which rollout strategy should we use for the next preview build on your devices?","options":[{"label":"Local Debug Metro Build","description":"Faster JS reload over USB/Wi-Fi, but requires the dev bundler running on PC.","value":"debug"},{"label":"Side-by-side Preview APK (Recommended)","description":"Installs com.t3tools.t3code.preview alongside the official Play Store app without touching its data.","value":"preview"},{"label":"Wait until all tests finish","description":"Hold off installation until both Robolectric and Android Auto DHU checks pass.","value":"wait"}],"multiSelect":false,"allowCustomAnswer":true}]}""",
        "alert_id" to "mock-long-$now",
        "alert_group" to "[\"mock-env\",\"mock-long\"]",
        "alert_title" to "Rollout Strategy",
        "alert_body" to "Which rollout strategy should we use for the next preview build on your devices?",
        "alert_path" to "/threads/mock-env/mock-long",
        "updated_at" to now.toString()
      )
      "input_long_steps" -> mapOf(
        "active" to "true",
        "activity_phase" to "waiting_for_input",
        "activity_active_count" to "1",
        "activity_attention_count" to "1",
        "activity_path" to "/threads/mock-env/mock-long-steps",
        "activity_line_0" to "Input\tRead-only workspace check\tCurrentProjects",
        "activity_detail" to "Step 5/6 · Ask preferred summary format",
        "activity_progress_done" to "4",
        "activity_progress_total" to "6",
        "input_payload" to """{"requestId":"mock-req-long-steps","questions":[{"id":"q1","header":"Summary Format","question":"Which summary format do you prefer?","options":[{"label":"Bullet list with file paths","description":"A structured bulleted breakdown including clickable file links for every Kotlin file found.","value":"bullets"},{"label":"Compact table (Recommended)","description":"A concise Markdown table showing each check and its result side by side.","value":"table"},{"label":"One-line verdict","description":"A single summary sentence combining the folder count, branch status, and Kotlin file count.","value":"verdict"}],"multiSelect":false,"allowCustomAnswer":true}]}""",
        "alert_id" to "mock-long-steps-$now",
        "alert_group" to "[\"mock-env\",\"mock-long-steps\"]",
        "alert_title" to "Read-only workspace check",
        "alert_body" to "Which summary format do you prefer?",
        "alert_path" to "/threads/mock-env/mock-long-steps",
        "updated_at" to now.toString()
      )
      "input_grid" -> mapOf(
        "active" to "true",
        "activity_phase" to "waiting_for_input",
        "activity_active_count" to "1",
        "activity_attention_count" to "1",
        "activity_path" to "/threads/mock-env/mock-grid",
        "activity_line_0" to "Input\tBuild Target\tCurrentProjects",
        "activity_detail" to "Which build artifact should we produce?",
        "input_payload" to """{"requestId":"mock-req-grid","questions":[{"id":"target","header":"Build Target","question":"Which build artifact should we produce?","options":[{"label":"ARM64 APK (Recommended)","description":"Fastest phone install","value":"arm64"},{"label":"Universal APK","description":"All Android ABIs","value":"universal"},{"label":"Debug APK","description":"With Metro hot reload","value":"debug"},{"label":"Desktop MSI","description":"Windows installer","value":"msi"}],"multiSelect":false,"allowCustomAnswer":true}]}""",
        "alert_id" to "mock-grid-$now",
        "alert_group" to "[\"mock-env\",\"mock-grid\"]",
        "alert_title" to "Build Target",
        "alert_body" to "Which build artifact should we produce?",
        "alert_path" to "/threads/mock-env/mock-grid",
        "updated_at" to now.toString()
      )
      "input_multiselect" -> mapOf(
        "active" to "true",
        "activity_phase" to "waiting_for_input",
        "activity_active_count" to "1",
        "activity_attention_count" to "1",
        "activity_path" to "/threads/mock-env/mock-multi",
        "activity_line_0" to "Input\tDevice Target Selection\tCurrentProjects",
        "activity_detail" to "Select which checks to run before pushing",
        "input_payload" to """{"requestId":"mock-req-multi","questions":[{"id":"checks","header":"Pre-push Checks","question":"Which verification steps should we run?","options":[{"label":"Robolectric Unit Tests (Recommended)","description":"Runs all Android notification and Auto unit tests across SDK 24-36.","value":"robolectric"},{"label":"Samsung S25 Ultra Smoke Install","description":"Builds arm64-v8a release APK and verifies first-screen launch.","value":"samsung"},{"label":"Android Auto DHU Projection","description":"Verifies CarAppService templates on Desktop Head Unit.","value":"dhu"}],"multiSelect":true,"allowCustomAnswer":true},{"id":"push","header":"Git Push","question":"Push to fork automatically if all selected checks pass?","options":[{"label":"Yes (Recommended)","description":"Push feat/android-notifications and feat/android-auto to fork.","value":"yes"},{"label":"Keep local","description":"Leave commits local until manual review.","value":"local"}],"multiSelect":false,"allowCustomAnswer":false}]}""",
        "alert_id" to "mock-multi-$now",
        "alert_group" to "[\"mock-env\",\"mock-multi\"]",
        "alert_title" to "Device Target Selection",
        "alert_body" to "Which verification steps should we run?",
        "alert_path" to "/threads/mock-env/mock-multi",
        "updated_at" to now.toString()
      )
      "done_auto" -> mapOf(
        "active" to "false",
        "activity_phase" to "completed",
        "activity_active_count" to "0",
        "activity_path" to "/threads/mock-env/mock-thread",
        "activity_line_0" to "Done\tT3 Code Android Auto Support\tCurrentProjects",
        "alert_id" to "mock-done-auto-$now",
        "alert_group" to "[\"mock-env\",\"mock-thread\"]",
        "alert_title" to "T3 Code Android Auto Support",
        "alert_body" to "Finished · CurrentProjects",
        "alert_path" to "/threads/mock-env/mock-thread",
        "updated_at" to now.toString()
      )
      else -> mapOf(
        "active" to "false",
        "activity_phase" to "completed",
        "activity_active_count" to "0",
        "activity_path" to "/threads/mock-env/mock-done",
        "activity_line_0" to "Done\tT3 Code Android Auto Support\tCurrentProjects",
        "activity_detail" to "All 4/4 steps done",
        "activity_progress_done" to "4",
        "activity_progress_total" to "4",
        "activity_expires_at" to (now + 900_000L).toString(),
        "alert_id" to "mock-done-$now",
        "alert_group" to "[\"mock-env\",\"mock-done\"]",
        "alert_title" to "T3 Code Android Auto Support",
        "alert_body" to "Finished · All 4/4 steps done",
        "alert_path" to "/threads/mock-env/mock-done",
        "updated_at" to now.toString()
      )
    }
    CarThreadStore.updateFromPush(context, data, now)
    AgentNotifications.showcase(context, scheme, data)
  }

  private class Session(val id: String, val title: String, val project: String) {
    val path = "/threads/mock-env/$id"

    fun finished(now: Long) = mapOf(
      "alert_only" to "true",
      "activity_phase" to "completed",
      "activity_path" to path,
      "activity_line_0" to "Done\t$title\t$project",
      "alert_id" to "$id-$now",
      "alert_group" to "[\"mock-env\",\"$id\"]",
      "alert_title" to title,
      "alert_body" to "Finished · $project",
      "alert_path" to path,
      "updated_at" to now.toString()
    )
  }

  private fun running(sessions: List<Session>, now: Long) = buildMap {
    put("active", "true")
    put("activity_phase", "running")
    put("activity_active_count", sessions.size.toString())
    put("activity_path", sessions.first().path)
    sessions.forEachIndexed { index, it ->
      put("activity_line_$index", "Working\t${it.title}\t${it.project}")
    }
    if (sessions.size > 1) {
      val rows = sessions.map {
        mapOf(
          "path" to it.path,
          "title" to it.title,
          "project" to it.project,
          "status" to "Working",
          "phase" to "running"
        )
      }
      put("activity_threads", JSONArray(rows).toString())
    }
    put("updated_at", now.toString())
  }

  private companion object {
    val LOGIN = Session("login", "Fix the login screen", "WardenPlus")
    val NOTES = Session("notes", "Write release notes", "AppKit")
    val SEARCH = Session("search", "Speed up job search", "JobFinder")
  }
}
