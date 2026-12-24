package expo.modules.t3agentnotifications

import android.app.Activity
import android.app.AlarmManager
import android.app.Application
import android.app.NotificationChannel
import android.app.Notification
import android.app.NotificationManager
import android.content.ComponentName
import android.content.Intent
import android.content.IntentFilter
import android.os.Build
import androidx.core.app.NotificationCompat
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleRegistry
import androidx.lifecycle.ProcessLifecycleOwner
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config

abstract class AgentNotificationsFixture {
  protected lateinit var context: Application
  protected lateinit var manager: NotificationManager
  protected lateinit var lifecycle: LifecycleRegistry

  @Before
  fun setUp() {
    context = RuntimeEnvironment.getApplication()
    manager = context.getSystemService(NotificationManager::class.java)
    shadowOf(manager).setNotificationsEnabled(true)
    lifecycle = ProcessLifecycleOwner.get().lifecycle as LifecycleRegistry
    lifecycle.currentState = Lifecycle.State.CREATED

    val launcher = ComponentName(context, Activity::class.java)
    shadowOf(context.packageManager).addActivityIfNotPresent(launcher)
    shadowOf(context.packageManager).addIntentFilterForActivity(
      launcher,
      IntentFilter(Intent.ACTION_MAIN).apply {
        addCategory(Intent.CATEGORY_LAUNCHER)
      }
    )
    AgentNotifications.clear(context)
    AgentNotifications.configure(context, "device", "user", "t3code-dev", true)
    AgentNotifications.setThreadOnScreen("/threads/environment/thread")
  }

  protected fun update(alertId: String, active: Boolean) = mapOf(
    "device_id" to "device",
    "user_hash" to "60a4ea94a99303630c40fff23f4de5c06a8f978289a3889f31edfac3b89f85d7",
    "updated_at" to System.currentTimeMillis().toString(),
    "active" to active.toString(),
    "activity_title" to "1 active agent",
    "activity_body" to "Test thread · Working",
    "activity_path" to "/threads/environment/thread",
    "alert_id" to alertId,
    "alert_group" to "environment/thread",
    "alert_title" to "Test thread",
    "alert_body" to "Done: Test project",
    "alert_path" to "/threads/environment/thread",
  )
}

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [24, 26, 33, 36], manifest = Config.NONE)
class AgentNotificationsTest : AgentNotificationsFixture() {
  @Test
  fun alertHistoryEvictsOnlyTheOldestEntryAfterCapacity() {
    lifecycle.currentState = Lifecycle.State.RESUMED
    for (id in 0..64) AgentNotifications.receive(context, update("alert-$id", false))
    lifecycle.currentState = Lifecycle.State.CREATED
    for (id in 1..64) AgentNotifications.receive(context, update("alert-$id", false))
    assertTrue(manager.activeNotifications.isEmpty())
    AgentNotifications.receive(context, update("alert-0", false))
    assertTrue(manager.activeNotifications.single().tag.startsWith("t3-agent-alert"))
  }

  @Test
  fun alertsStackByThreadGroup() {
    AgentNotifications.receive(context, update("grouped", false))
    assertEquals("environment/thread", manager.activeNotifications.single().notification.group)
  }

  @Test
  fun missingLauncherDoesNotDiscardTheAlert() {
    shadowOf(context.packageManager).removeActivity(ComponentName(context, Activity::class.java))
    AgentNotifications.receive(context, update("no-launcher", false))
    assertEquals(
      "Test thread",
      manager.activeNotifications.single().notification.extras.getString(Notification.EXTRA_TITLE)
    )
  }

  @Test
  fun foregroundAlertsForThreadsThatAreNotOnScreen() {
    lifecycle.currentState = Lifecycle.State.RESUMED
    AgentNotifications.setThreadOnScreen("/threads/environment/other")
    AgentNotifications.receive(context, update("elsewhere", false))
    assertTrue(manager.activeNotifications.single().tag.startsWith("t3-agent-alert"))
  }

  @Test
  fun foregroundSuppressesAlertsWhileOngoingActivityStillUpdatesAndClears() {
    lifecycle.currentState = Lifecycle.State.RESUMED

    AgentNotifications.receive(context, update("attention", true))

    val ongoing = manager.activeNotifications.single()
    assertEquals("t3-agent-activity", ongoing.tag)
    assertEquals("1 active agent", ongoing.notification.extras.getString(Notification.EXTRA_TITLE))
    assertTrue(ongoing.notification.flags and Notification.FLAG_ONGOING_EVENT != 0)

    AgentNotifications.receive(context, update("completion", false))

    assertTrue(manager.activeNotifications.isEmpty())
  }

  @Test
  fun retryOfForegroundSuppressedAlertDoesNotAppearAfterBackgrounding() {
    lifecycle.currentState = Lifecycle.State.RESUMED
    val suppressed = update("foreground-completion", false)
    AgentNotifications.receive(context, suppressed)
    lifecycle.currentState = Lifecycle.State.CREATED

    AgentNotifications.receive(context, suppressed)

    assertTrue(manager.activeNotifications.isEmpty())

    AgentNotifications.receive(context, update("later-background-completion", false))

    assertTrue(manager.activeNotifications.single().tag.startsWith("t3-agent-alert"))
  }

  @Test
  fun returningToForegroundSuppressesNewAlertsWithoutRemovingPreviousOnes() {
    AgentNotifications.receive(context, update("background-completion", false))
    lifecycle.currentState = Lifecycle.State.RESUMED

    AgentNotifications.receive(
      context,
      update("foreground-completion", false) + ("alert_body" to "Suppressed in foreground")
    )

    val alert = manager.activeNotifications.single().notification
    val text = alert.extras.getCharSequence(Notification.EXTRA_TEXT).toString()
    assertEquals("Done: Test project", text)
  }

  @Test
  fun repeatedThreadAlertsReplaceOneNotificationAndClear() {
    val earlier = (System.currentTimeMillis() - 1000).toString()
    val late = mapOf("alert_body" to "Late", "updated_at" to earlier)
    AgentNotifications.receive(context, update("first", false))
    AgentNotifications.receive(context, update("second", false) + ("alert_body" to "Failed"))
    AgentNotifications.receive(context, update("late", false) + late)

    val alert = manager.activeNotifications.single()
    val text = alert.notification.extras.getCharSequence(Notification.EXTRA_TEXT).toString()
    assertEquals("Failed", text)
    manager.cancel(alert.tag, alert.id)
    AgentNotifications.receive(context, update("late-after-swipe", false) + late)
    assertTrue(manager.activeNotifications.isEmpty())

    AgentNotifications.clear(context)
    assertTrue(manager.activeNotifications.isEmpty())
  }

  @Test
  fun groupedAlertDisplaysEveryThreadAndRetriesStaySilent() {
    val titles = (1..5).map { "Thread $it " + "x".repeat(111) }.joinToString(", ")
    // The relay omits alert_group when one alert covers several threads.
    val grouped = update("group-completion", false) - "alert_group" + mapOf(
      "alert_title" to "5 agents finished",
      "alert_body" to titles,
      "alert_path" to "/",
    )

    AgentNotifications.receive(context, grouped)
    AgentNotifications.receive(
      context,
      grouped + ("alert_body" to "A retry must not replace this alert")
    )

    val alert = manager.activeNotifications.single()
    assertEquals("5 agents finished", alert.notification.extras.getString(Notification.EXTRA_TITLE))
    assertEquals(titles, alert.notification.extras.getString(Notification.EXTRA_BIG_TEXT))
    assertEquals("t3code-dev://", shadowOf(alert.notification.contentIntent).savedIntent.dataString)
  }

  @Test
  fun foregroundGroupForOtherThreadsAlertsOnceAcrossBackgroundRetry() {
    val grouped = update("group-attention", true) - "alert_group" + mapOf(
      "alert_title" to "2 agents need attention",
      "alert_body" to "First thread, Second thread",
      "alert_path" to "/",
    )
    lifecycle.currentState = Lifecycle.State.RESUMED
    AgentNotifications.receive(context, grouped)
    assertEquals(1, manager.activeNotifications.count { it.tag.startsWith("t3-agent-alert") })
    lifecycle.currentState = Lifecycle.State.CREATED
    AgentNotifications.receive(context, grouped)

    assertEquals(2, manager.activeNotifications.size)
    assertEquals(1, manager.activeNotifications.count { it.tag == "t3-agent-activity" })
    assertEquals(1, manager.activeNotifications.count { it.tag.startsWith("t3-agent-alert") })
  }

  @Test
  fun reopeningSameAccountPreservesCardsDeduplicationAndDismissal() {
    val message = update("attention", true)
    AgentNotifications.receive(context, message)
    AgentNotifications.configure(context, "device", "user", "t3code-dev", true)
    assertEquals(2, manager.activeNotifications.size)
    AgentNotifications.dismiss(context)
    AgentNotifications.configure(context, "device", "user", "t3code-dev", true)
    AgentNotifications.receive(context, message)
    assertTrue(manager.activeNotifications.single().tag.startsWith("t3-agent-alert"))
  }

  @Test
  fun changingAccountOrDeviceClearsOldCardsAndRejectsOldPushes() {
    AgentNotifications.receive(context, update("attention", true))
    AgentNotifications.configure(context, "device", "different-user", "t3code-dev", true)
    AgentNotifications.receive(context, update("attention", true))
    assertTrue(manager.activeNotifications.isEmpty())
    AgentNotifications.configure(context, "different-device", "user", "t3code-dev", true)
    AgentNotifications.receive(context, update("attention", true))
    assertTrue(manager.activeNotifications.isEmpty())
    AgentNotifications.clear(context)
    AgentNotifications.receive(context, update("attention", true))
    assertTrue(manager.activeNotifications.isEmpty())
  }

  @Test
  fun expandedActivityShowsFiveRowsAndUsesThePriorityThreadRoute() {
    lifecycle.currentState = Lifecycle.State.RESUMED
    val lines =
      listOf(
        "Approval: First · Project",
        "Input: Second · Project",
        "Failed: Third · Project",
        "Working: Fourth · Project",
        "Done: Fifth · Project"
      )
    AgentNotifications.receive(
      context,
      update("attention", true) +
        lines.mapIndexed { index, line -> "activity_line_$index" to line }.toMap()
    )
    val card = manager.activeNotifications.single().notification
    assertEquals(lines.joinToString("\n"), card.extras.getString(Notification.EXTRA_BIG_TEXT))
    assertEquals(
      "t3code-dev://threads/environment/thread",
      shadowOf(card.contentIntent).savedIntent.dataString
    )
  }

  @Test
  fun quietWorkUsesAbsoluteRelayLifetimeInsteadOfTenMinuteRemoval() {
    lifecycle.currentState = Lifecycle.State.RESUMED
    val expiresAt = System.currentTimeMillis() + 2 * 60 * 60 * 1000L
    AgentNotifications.receive(
      context,
      update("work", true) + ("activity_expires_at" to expiresAt.toString())
    )
    val card = manager.activeNotifications.single().notification
    assertTimeout(card, 119 * 60 * 1000L..120 * 60 * 1000L)
  }

  @Test
  fun finishedCardIsRetainedSilentlyAndExpiresAtTheOriginalDeadline() {
    lifecycle.currentState = Lifecycle.State.RESUMED
    val expiresAt = System.currentTimeMillis() + 15 * 60 * 1000L
    val finished = update("finished", false) + mapOf(
      "activity_title" to "Agent work failed",
      "activity_body" to "Failed: Test thread · Project",
      "activity_expires_at" to expiresAt.toString(),
    )
    AgentNotifications.receive(context, finished)
    val card = manager.activeNotifications.single().notification
    assertEquals("Agent work failed", card.extras.getString(Notification.EXTRA_TITLE))
    assertEquals(Build.VERSION.SDK_INT >= 36, card.flags and Notification.FLAG_ONGOING_EVENT != 0)
    assertTimeout(card, 1..15 * 60 * 1000L)
    AgentNotifications.receive(
      context,
      finished + ("activity_expires_at" to (System.currentTimeMillis() - 1).toString())
    )
    assertTrue(manager.activeNotifications.isEmpty())
  }

  @Test
  fun dismissalIncludesFinishedReplaysAndANewRunRearmsTheCard() {
    lifecycle.currentState = Lifecycle.State.RESUMED
    AgentNotifications.receive(context, update("work", true))
    AgentNotifications.dismiss(context)
    val finished =
      update("finished", false) +
        ("activity_expires_at" to (System.currentTimeMillis() + 900000).toString())
    AgentNotifications.receive(context, finished)
    AgentNotifications.receive(context, finished)
    assertTrue(manager.activeNotifications.isEmpty())
    AgentNotifications.receive(context, update("new-work", true))
    assertEquals("t3-agent-activity", manager.activeNotifications.single().tag)
    AgentNotifications.configure(context, "device", "user", "t3code-dev", false)
    assertTrue(manager.activeNotifications.isEmpty())
  }

  @Test
  fun severalThreadsListEveryRowWithItsStatusAndActionsFollowThePriorityThread() {
    lifecycle.currentState = Lifecycle.State.RESUMED
    val title = "A long thread title that should wrap rather than disappear"
    val data = update("attention", true) + mapOf(
      "activity_line_0" to "Approval	$title	Project",
      "activity_line_1" to "Working	Another thread	Other project",
      "activity_phase" to "waiting_for_approval",
      "activity_active_count" to "8",
      "activity_attention_count" to "1",
    )
    AgentNotifications.receive(context, data)
    val card = manager.activeNotifications.single().notification
    assertEquals("1 needs you", card.extras.getCharSequence(Notification.EXTRA_TITLE).toString())
    assertEquals("8 active", card.extras.getString(Notification.EXTRA_SUB_TEXT))
    assertEquals(
      "Approval $title · Project\nWorking Another thread · Other project",
      card.extras.getCharSequence(Notification.EXTRA_BIG_TEXT).toString()
    )
    assertEquals(
      "Approval $title · Project",
      card.extras.getCharSequence(Notification.EXTRA_TEXT).toString()
    )
    assertTrue(card.actions.isNullOrEmpty())
    assertEquals(
      "t3code-dev://threads/environment/thread",
      shadowOf(card.contentIntent).savedIntent.dataString
    )
    assertEquals("Approve", card.extras.getString(NotificationCompat.EXTRA_SHORT_CRITICAL_TEXT))

    AgentNotifications.receive(
      context,
      data + mapOf(
        "activity_phase" to "waiting_for_input",
        "activity_attention_count" to "2",
        "activity_path" to "/threads/another-environment/another-thread",
      )
    )
    val next = manager.activeNotifications.single().notification
    assertEquals("2 need you", next.extras.getCharSequence(Notification.EXTRA_TITLE).toString())
    assertTrue(next.actions.isNullOrEmpty())
    assertEquals(
      "t3code-dev://threads/another-environment/another-thread",
      shadowOf(next.contentIntent).savedIntent.dataString
    )
    assertEquals("Answer", next.extras.getString(NotificationCompat.EXTRA_SHORT_CRITICAL_TEXT))
  }

  @Test
  fun waitingCardsIgnoreMutableThreadTimestampsEvenAfterRename() {
    lifecycle.currentState = Lifecycle.State.RESUMED
    val now = System.currentTimeMillis()
    for (phase in listOf("waiting_for_approval", "waiting_for_input")) {
      val status = if (phase == "waiting_for_approval") "Approval" else "Input"
      for ((title, updatedAt) in listOf("Original" to now - 1200000L, "Renamed" to now)) {
        AgentNotifications.receive(
          context,
          update("waiting", true) + mapOf(
            "activity_line_0" to "$status\t$title\tProject",
            "activity_phase" to phase,
            "activity_since" to updatedAt.toString()
          )
        )
        val card = manager.activeNotifications.single().notification
        assertEquals(title, card.extras.getCharSequence(Notification.EXTRA_TITLE).toString())
        assertFalse(card.extras.getBoolean(Notification.EXTRA_SHOW_WHEN))
        assertFalse(card.extras.getBoolean(Notification.EXTRA_SHOW_CHRONOMETER))
      }
    }
  }

  @Test
  fun aSingleThreadUsesSubTextAndProgressStyleOnAndroid16() {
    lifecycle.currentState = Lifecycle.State.RESUMED
    val data = update("work", true) + mapOf(
      "activity_line_0" to "Working	Update dashboard	Project",
      "activity_phase" to "running",
    )
    AgentNotifications.receive(context, data)
    val working = manager.activeNotifications.single().notification
    assertEquals(
      "Update dashboard",
      working.extras.getCharSequence(Notification.EXTRA_TITLE).toString()
    )
    assertEquals(
      "Working",
      working.extras.getCharSequence(Notification.EXTRA_TEXT).toString()
    )
    assertEquals("Project", working.extras.getString(Notification.EXTRA_SUB_TEXT))
    assertEquals("Working", working.extras.getString(NotificationCompat.EXTRA_SHORT_CRITICAL_TEXT))
    assertFalse(working.extras.getBoolean(Notification.EXTRA_SHOW_CHRONOMETER))
    val expectedTemplate = "android.app.Notification\$BigTextStyle"
    assertEquals(expectedTemplate, working.extras.getString(Notification.EXTRA_TEMPLATE))
    for (phase in listOf(
      "waiting_for_approval",
      "waiting_for_input",
      "stale",
      "failed",
      "completed"
    )) {
      val active = phase != "failed" && phase != "completed"
      AgentNotifications.receive(
        context,
        data + mapOf(
          "activity_phase" to phase,
          "active" to active.toString(),
          "activity_expires_at" to (System.currentTimeMillis() + 900000).toString(),
        )
      )
      val card = manager.activeNotifications.single().notification
      assertEquals(expectedTemplate, card.extras.getString(Notification.EXTRA_TEMPLATE))
      assertEquals(
        active || Build.VERSION.SDK_INT >= 36,
        NotificationCompat.isRequestPromotedOngoing(card)
      )
      if (!active) {
        assertEquals(
          if (Build.VERSION.SDK_INT < 36) {
            null
          } else if (phase == "failed") {
            "Failed"
          } else {
            "Done"
          },
          card.extras.getString(NotificationCompat.EXTRA_SHORT_CRITICAL_TEXT)
        )
        assertEquals(0, card.actions?.size ?: 0)
      }
    }
  }

  @Test
  fun singleThreadDetailAndTaskSegmentsRenderCleanly() {
    lifecycle.currentState = Lifecycle.State.RESUMED
    AgentNotifications.receive(
      context,
      update("tasks", true) + mapOf(
        "activity_line_0" to "Working	Refactor parser	CurrentProjects",
        "activity_phase" to "running",
        "activity_detail" to "Running unit tests (2/4)",
        "activity_progress_done" to "2",
        "activity_progress_total" to "4",
      )
    )
    val card = manager.activeNotifications.single().notification
    assertEquals(0, card.flags and Notification.FLAG_AUTO_CANCEL)
    assertEquals("Refactor parser", card.extras.getCharSequence(Notification.EXTRA_TITLE).toString())
    assertEquals("CurrentProjects", card.extras.getString(Notification.EXTRA_SUB_TEXT))
    assertEquals(
      "Working · Running unit tests (2/4)",
      card.extras.getCharSequence(Notification.EXTRA_TEXT).toString()
    )
    if (Build.VERSION.SDK_INT >= 36) {
      assertEquals(
        "android.app.Notification\$ProgressStyle",
        card.extras.getString(Notification.EXTRA_TEMPLATE)
      )
      assertEquals(5, card.extras.getInt(NotificationCompat.EXTRA_PROGRESS))
    }
  }

  @Test
  fun singleThreadAlertIncludesAndroidAutoMessagingActionsAndSyncsCarStore() {
    AgentNotifications.receive(
      context,
      update("auto-alert", false) + mapOf(
        "activity_line_0" to "Done	Fix build	CurrentProjects",
        "activity_phase" to "completed",
      )
    )
    val alert = manager.activeNotifications.single { it.tag.startsWith("t3-agent-alert") }
    assertEquals(
      "android.app.Notification\$MessagingStyle",
      alert.notification.extras.getString(Notification.EXTRA_TEMPLATE)
    )
    val actionTitles = alert.notification.actions.map { it.title.toString() }
    assertEquals(listOf("Reply", "Mark as read"), actionTitles)
    assertEquals(
      AgentAutoMessaging.EXTRA_VOICE_REPLY,
      alert.notification.actions[0].remoteInputs?.single()?.resultKey
    )

    val threads = CarThreadStore.loadThreads(context)
    assertEquals(1, threads.size)
    assertEquals("/threads/environment/thread", threads.single().path)

    val replyIntent = shadowOf(alert.notification.actions[0].actionIntent).savedIntent
    val results = android.os.Bundle().apply {
      putCharSequence(AgentAutoMessaging.EXTRA_VOICE_REPLY, "Ship it")
    }
    androidx.core.app.RemoteInput.addResultsToIntent(
      arrayOf(
        androidx.core.app.RemoteInput.Builder(AgentAutoMessaging.EXTRA_VOICE_REPLY).build()
      ),
      replyIntent,
      results
    )
    AgentAutoReplyReceiver().onReceive(context, replyIntent)
    val pending = CarThreadStore.consumePendingActions(context)
    assertEquals(1, pending.size)
    assertEquals("reply", pending.single().kind)
    assertEquals("Ship it", pending.single().text)

    val readIntent = shadowOf(alert.notification.actions[1].actionIntent).savedIntent
    AgentAutoReadReceiver().onReceive(context, readIntent)
    assertTrue(manager.activeNotifications.none { it.tag.startsWith("t3-agent-alert") })
  }

  @Test
  fun olderRelayRowsStillSelectTheNativeStateAndAction() {
    lifecycle.currentState = Lifecycle.State.RESUMED
    AgentNotifications.receive(
      context,
      update("input", true) + mapOf(
        "activity_line_0" to "Input	Choose an icon	Project",
      )
    )
    val card = manager.activeNotifications.single().notification
    assertEquals("Choose an icon", card.extras.getCharSequence(Notification.EXTRA_TITLE).toString())
    assertTrue(card.actions.isNullOrEmpty())
    assertEquals("Answer", card.extras.getString(NotificationCompat.EXTRA_SHORT_CRITICAL_TEXT))
    assertFalse(card.extras.getBoolean(Notification.EXTRA_SHOW_CHRONOMETER))
  }

  @Test
  fun multipleAgentsUseTheChipCountAndFinishedThreadsRemainInTheSummary() {
    lifecycle.currentState = Lifecycle.State.RESUMED
    val data = update("multiple", true) + mapOf(
      "activity_line_0" to "Working	Build feature	Project",
      "activity_line_1" to "Done	Write tests	Project",
      "activity_phase" to "running",
      "activity_active_count" to "2",
    )
    AgentNotifications.receive(context, data)
    val card = manager.activeNotifications.single().notification
    assertEquals("2 live", card.extras.getString(NotificationCompat.EXTRA_SHORT_CRITICAL_TEXT))
    assertEquals("2 working", card.extras.getCharSequence(Notification.EXTRA_TITLE).toString())
    assertEquals("Project · 2 active", card.extras.getString(Notification.EXTRA_SUB_TEXT))
    assertEquals(
      "Working Build feature\nDone Write tests",
      card.extras.getCharSequence(Notification.EXTRA_BIG_TEXT).toString()
    )
    AgentNotifications.receive(context, data + ("activity_active_count" to "15"))
    assertEquals(
      "9+ live",
      manager.activeNotifications.single().notification.extras
        .getString(NotificationCompat.EXTRA_SHORT_CRITICAL_TEXT)
    )
    AgentNotifications.receive(
      context,
      data + mapOf(
        "activity_line_0" to "Failed	Build feature	Project",
        "activity_phase" to "failed",
        "activity_active_count" to "0",
        "active" to "false",
        "activity_expires_at" to (System.currentTimeMillis() + 900000).toString(),
      )
    )
    val finished = manager.activeNotifications.single().notification
    assertEquals(
      "Finished, 1 failed",
      finished.extras.getCharSequence(Notification.EXTRA_TITLE).toString()
    )
    assertEquals("Project · 2 threads", finished.extras.getString(Notification.EXTRA_SUB_TEXT))
  }

  private fun assertTimeout(card: Notification, expected: LongRange) {
    if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
      assertTrue(card.timeoutAfter in expected)
      assertTrue(
        shadowOf(context.getSystemService(AlarmManager::class.java)).scheduledAlarms.isEmpty()
      )
    } else {
      val alarm = shadowOf(
        context.getSystemService(AlarmManager::class.java)
      ).scheduledAlarms.single()
      assertTrue(alarm.triggerAtTime - System.currentTimeMillis() in expected)
      assertEquals(AlarmManager.RTC_WAKEUP, alarm.type)
    }
  }

  @Test
  @Config(sdk = [24, 25])
  fun legacyExpiryRemovesOnlyTheCardAndCannotRemoveANewerRun() {
    val alarms = shadowOf(context.getSystemService(AlarmManager::class.java))
    val expiresAt = System.currentTimeMillis() + 900000
    AgentNotifications.receive(
      context,
      update("done", false) + ("activity_expires_at" to expiresAt.toString())
    )
    val oldExpiry = alarms.scheduledAlarms.single().operation!!
    AgentNotifications.receive(context, update("next-run", true))
    assertEquals(1, alarms.scheduledAlarms.size)
    val receiver = AgentActivityExpiryReceiver()
    receiver.onReceive(context, shadowOf(oldExpiry).savedIntent)
    AgentNotifications.expire(context, expiresAt + 60_000)
    assertEquals(1, manager.activeNotifications.count { it.tag == "t3-agent-activity" })
    AgentNotifications.expire(context, expiresAt + 2 * 60 * 60 * 1000L)
    assertEquals(1, manager.activeNotifications.count { it.tag.startsWith("t3-agent-alert") })
    assertTrue(manager.activeNotifications.none { it.tag == "t3-agent-activity" })
    assertTrue(alarms.scheduledAlarms.isEmpty())
  }

  @Test
  @Config(sdk = [24, 25])
  fun legacyExpiryIsCancelledOnDismissDisableAndSignOut() {
    val alarms = shadowOf(context.getSystemService(AlarmManager::class.java))
    AgentNotifications.receive(context, update("work", true))
    AgentNotifications.dismiss(context)
    assertTrue(alarms.scheduledAlarms.isEmpty())
    AgentNotifications.configure(context, "device", "user", "t3code-dev", false)
    AgentNotifications.configure(context, "device", "user", "t3code-dev", true)
    AgentNotifications.receive(context, update("work", true))
    assertEquals(1, alarms.scheduledAlarms.size)
    AgentNotifications.configure(context, "device", "user", "t3code-dev", false)
    assertTrue(alarms.scheduledAlarms.isEmpty())
    AgentNotifications.configure(context, "device", "user", "t3code-dev", true)
    AgentNotifications.receive(context, update("work", true))
    AgentNotifications.clear(context)
    assertTrue(alarms.scheduledAlarms.isEmpty())
    assertTrue(manager.activeNotifications.isEmpty())
  }

  @Test
  fun alertsAndActivityUseVersionAppropriatePriorityAndPromotion() {
    AgentNotifications.receive(context, update("work", true))
    val alerts = manager.activeNotifications.filter { it.tag.startsWith("t3-agent-alert") }
    val alert = alerts.single().notification
    val card = manager.activeNotifications.single { it.tag == "t3-agent-activity" }.notification
    if (Build.VERSION.SDK_INT < Build.VERSION_CODES.O) {
      assertEquals(Notification.PRIORITY_HIGH, alert.priority)
      assertTrue(alert.defaults and Notification.DEFAULT_SOUND != 0)
      assertEquals(Notification.PRIORITY_LOW, card.priority)
      assertEquals(0, card.defaults)
    } else {
      assertEquals(
        NotificationManager.IMPORTANCE_HIGH,
        manager.getNotificationChannel(alert.channelId).importance
      )
      assertEquals(
        NotificationManager.IMPORTANCE_LOW,
        manager.getNotificationChannel(card.channelId).importance
      )
    }
    assertTrue(NotificationCompat.isRequestPromotedOngoing(card))
    assertFalse(NotificationCompat.isRequestPromotedOngoing(alert))
    // Robolectric's API 36 image predates the shipped Live Update rules;
    // its hasPromotableCharacteristics() incorrectly requires colorization.
    assertFalse(card.extras.getBoolean(NotificationCompat.EXTRA_COLORIZED))
    assertTrue(card.flags and Notification.FLAG_ONGOING_EVENT != 0)
    assertEquals(Notification.VISIBILITY_PRIVATE, card.visibility)
  }

  @Test
  fun liveUpdateChipChangesWithActivityAndShowsDoneOnCompletion() {
    lifecycle.currentState = Lifecycle.State.RESUMED
    AgentNotifications.receive(context, update("work", true))
    assertEquals(
      "Active",
      manager.activeNotifications.single().notification.extras
        .getString(NotificationCompat.EXTRA_SHORT_CRITICAL_TEXT)
    )
    AgentNotifications.receive(context, update("input", true) + ("activity_chip" to "Review"))
    val activeCard = manager.activeNotifications.single().notification
    assertEquals(
      "Review",
      activeCard.extras.getString(NotificationCompat.EXTRA_SHORT_CRITICAL_TEXT)
    )
    assertTrue(NotificationCompat.isRequestPromotedOngoing(activeCard))

    AgentNotifications.receive(
      context,
      update("done", false) + mapOf(
        "activity_chip" to "Review",
        "activity_expires_at" to (System.currentTimeMillis() + 900000).toString()
      )
    )
    val finishedCard = manager.activeNotifications.single().notification
    val promoted = Build.VERSION.SDK_INT >= 36
    assertEquals(
      if (promoted) "Done" else null,
      finishedCard.extras.getString(NotificationCompat.EXTRA_SHORT_CRITICAL_TEXT)
    )
    assertEquals(promoted, NotificationCompat.isRequestPromotedOngoing(finishedCard))
    assertEquals(promoted, finishedCard.flags and Notification.FLAG_ONGOING_EVENT != 0)
  }

  @Test
  fun blankTitleCannotMakeAnActivityIneligibleForPromotion() {
    lifecycle.currentState = Lifecycle.State.RESUMED
    AgentNotifications.receive(context, update("work", true) + ("activity_title" to "  "))
    assertEquals(
      "Agent activity",
      manager.activeNotifications.single().notification.extras.getString(Notification.EXTRA_TITLE)
    )
  }

  @Test
  fun expiredMalformedAndFutureMessagesCannotDisplayOrPoisonLaterUpdates() {
    val invalid = update("invalid", true)
    AgentNotifications.receive(context, invalid - "updated_at")
    AgentNotifications.receive(context, invalid + ("updated_at" to "invalid"))
    AgentNotifications.receive(
      context,
      invalid + ("updated_at" to (System.currentTimeMillis() - 600001).toString())
    )
    AgentNotifications.receive(
      context,
      invalid + ("updated_at" to (System.currentTimeMillis() + 3600000).toString())
    )
    assertTrue(manager.activeNotifications.isEmpty())
    AgentNotifications.receive(context, update("valid", true))
    assertEquals(2, manager.activeNotifications.size)
  }

  @Test
  fun deniedPermissionDoesNotConsumeAnAlertBeforeTheUserAllowsNotifications() {
    shadowOf(manager).setNotificationsEnabled(false)
    val message = update("attention", true)
    AgentNotifications.receive(context, message)
    assertTrue(manager.activeNotifications.isEmpty())
    shadowOf(manager).setNotificationsEnabled(true)
    AgentNotifications.receive(context, message)
    assertEquals(2, manager.activeNotifications.size)
  }
}

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [26, 33, 36], manifest = Config.NONE)
class AgentNotificationChannelsTest {
  @Test
  fun mutedAlertChannelKeepsTheSameActivityThroughCompletionUntilDismissedOrExpired() {
    val context = RuntimeEnvironment.getApplication()
    val manager = context.getSystemService(NotificationManager::class.java)
    shadowOf(manager).setNotificationsEnabled(true)
    AgentNotifications.clear(context)
    AgentNotifications.configure(context, "device", "user", "t3code-dev", true)
    val running = mapOf(
      "device_id" to "device",
      "user_hash" to "60a4ea94a99303630c40fff23f4de5c06a8f978289a3889f31edfac3b89f85d7",
      "updated_at" to System.currentTimeMillis().toString(),
      "active" to "true",
      "activity_title" to "Agent activity"
    )
    manager.createNotificationChannel(
      NotificationChannel("agent-alerts", "Agent alerts", NotificationManager.IMPORTANCE_NONE)
    )
    AgentNotifications.receive(context, running)
    val initialCard = manager.activeNotifications.single()
    assertEquals("t3-agent-activity", initialCard.tag)

    AgentNotifications.configure(context, "device", "user", "t3code-dev", true)
    AgentNotifications.receive(
      context,
      running + mapOf(
        "activity_phase" to "waiting_for_approval",
        "activity_attention_count" to "1"
      )
    )
    val card = manager.activeNotifications.single().notification
    assertEquals("Approve", card.extras.getString(NotificationCompat.EXTRA_SHORT_CRITICAL_TEXT))

    val finished = running + mapOf(
      "active" to "false",
      "activity_phase" to "completed",
      "activity_line_0" to "Done\tTest thread\tTest project",
      "activity_expires_at" to (System.currentTimeMillis() + 900000).toString()
    )
    AgentNotifications.receive(context, finished)
    AgentNotifications.receive(context, finished)
    val completedCard = manager.activeNotifications.single()
    assertEquals(initialCard.id, completedCard.id)
    assertEquals(initialCard.tag, completedCard.tag)
    assertEquals("agent-activity", completedCard.notification.channelId)
    assertEquals(
      "Test thread",
      completedCard.notification.extras.getString(Notification.EXTRA_TITLE)
    )
    assertEquals(
      "Finished",
      completedCard.notification.extras.getCharSequence(Notification.EXTRA_TEXT).toString()
    )
    assertEquals(
      "Test project",
      completedCard.notification.extras.getString(Notification.EXTRA_SUB_TEXT)
    )
    val promoted = Build.VERSION.SDK_INT >= 36
    assertEquals(promoted, NotificationCompat.isRequestPromotedOngoing(completedCard.notification))
    assertEquals(
      promoted,
      completedCard.notification.flags and Notification.FLAG_ONGOING_EVENT != 0
    )
    assertEquals(
      if (promoted) "Done" else null,
      completedCard.notification.extras.getString(NotificationCompat.EXTRA_SHORT_CRITICAL_TEXT)
    )

    assertTrue(completedCard.notification.actions.isNullOrEmpty())
    val deleteIntent = completedCard.notification.deleteIntent
    assertTrue(deleteIntent != null)
    AgentActivityDismissReceiver().onReceive(context, shadowOf(deleteIntent).savedIntent)
    AgentNotifications.receive(context, finished)
    assertTrue(manager.activeNotifications.isEmpty())

    AgentNotifications.receive(context, running)
    assertEquals("t3-agent-activity", manager.activeNotifications.single().tag)
    AgentNotifications.receive(
      context,
      finished + ("activity_expires_at" to (System.currentTimeMillis() - 1).toString())
    )
    assertTrue(manager.activeNotifications.isEmpty())
  }
}

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [24, 26, 33, 36], manifest = Config.NONE)
class AgentNotificationsCompletionTest : AgentNotificationsFixture() {
  private fun finished(alertId: String, expiresAt: Long) = update(alertId, false) + mapOf(
    "activity_line_0" to "Done\tTest thread\tTest project",
    "activity_phase" to "completed",
    "activity_expires_at" to expiresAt.toString(),
  )

  @Test
  fun backgroundCompletionAlertsAndClearsOngoingActivity() {
    lifecycle.currentState = Lifecycle.State.RESUMED
    AgentNotifications.receive(context, update("running", true))
    lifecycle.currentState = Lifecycle.State.CREATED

    val expiresAt = System.currentTimeMillis() + 900000
    val completion = finished("completion", expiresAt)
    AgentNotifications.receive(context, completion)
    AgentNotifications.receive(context, completion)
    AgentNotifications.receive(context, completion.filterKeys { !it.startsWith("alert_") })

    val alert = manager.activeNotifications.single()
    assertTrue(alert.tag.startsWith("t3-agent-alert"))
    assertEquals("Test thread", alert.notification.extras.getString(Notification.EXTRA_TITLE))
    assertFalse(alert.notification.flags and Notification.FLAG_ONGOING_EVENT != 0)
    AgentNotifications.receive(context, update("next-run", true))
    assertEquals(1, manager.activeNotifications.count { it.tag == "t3-agent-activity" })

    // An alert for another thread, or a card that also lists another result, stays.
    AgentNotifications.receive(
      context,
      finished("other-thread", expiresAt + 60000) + ("alert_path" to "/threads/other/thread")
    )
    assertEquals(1, manager.activeNotifications.count { it.tag == "t3-agent-activity" })
    AgentNotifications.receive(
      context,
      finished("with-muted-result", expiresAt + 120000) +
        ("activity_line_1" to "Done\tMuted thread\tOther project")
    )
    assertEquals(1, manager.activeNotifications.count { it.tag == "t3-agent-activity" })
  }

  @Test
  @Config(sdk = [26, 33, 36])
  fun blockedAlertChannelKeepsTheFinishedCard() {
    manager.getNotificationChannel("agent-alerts").importance = NotificationManager.IMPORTANCE_NONE
    AgentNotifications.receive(
      context,
      finished("completion", System.currentTimeMillis() + 900000)
    )
    assertEquals(1, manager.activeNotifications.count { it.tag == "t3-agent-activity" })
  }

  @Test
  fun reorderedActivityDoesNotEraseNewerCardOrDropAnIndependentAlert() {
    val now = System.currentTimeMillis()
    AgentNotifications.receive(context, update("new", true) + ("updated_at" to now.toString()))
    AgentNotifications.receive(
      context,
      finished("older-alert", now + 900000) + ("updated_at" to (now - 1000).toString())
    )
    assertEquals(2, manager.activeNotifications.size)
    assertEquals(1, manager.activeNotifications.count { it.tag == "t3-agent-activity" })
    // A newer replay of a finish can show its card before the original alert lands.
    val finish = finished("finish", now + 960000)
    AgentNotifications.receive(
      context,
      finish.filterKeys { !it.startsWith("alert_") } + ("updated_at" to (now + 2000).toString())
    )
    assertEquals(1, manager.activeNotifications.count { it.tag == "t3-agent-activity" })
    AgentNotifications.receive(
      context,
      finish + mapOf("updated_at" to (now + 1000).toString(), "alert_body" to "Finished")
    )
    assertTrue(manager.activeNotifications.none { it.tag == "t3-agent-activity" })
    val alert = manager.activeNotifications.single().notification
    assertEquals("Finished", alert.extras.getCharSequence(Notification.EXTRA_TEXT).toString())
    AgentNotifications.receive(
      context,
      finished("previous-run", now + 900000) + ("updated_at" to now.toString())
    )
    AgentNotifications.receive(
      context,
      finish.filterKeys { !it.startsWith("alert_") } + ("updated_at" to (now + 3000).toString())
    )
    assertTrue(manager.activeNotifications.none { it.tag == "t3-agent-activity" })
    shadowOf(manager).setNotificationsEnabled(false)
    AgentNotifications.receive(context, update("revoked-permission", true))
    assertEquals(1, manager.activeNotifications.size)
  }

  @Test
  fun approvalAlertShowsDirectApproveAndDenyActions() {
    val now = System.currentTimeMillis()
    AgentNotifications.showcase(
      context,
      "t3code-preview",
      mapOf(
        "active" to "true",
        "activity_phase" to "waiting_for_approval",
        "activity_path" to "/threads/env-1/thread-1",
        "activity_line_0" to "Approval\tDeploy\tCurrentProjects",
        "activity_progress_done" to "1",
        "activity_progress_total" to "3",
        "request_id" to "req-approve-1",
        "alert_id" to "alert-approve-1",
        "alert_group" to "env-1/thread-1",
        "alert_title" to "Deploy",
        "alert_body" to "Run adb install?",
        "alert_path" to "/threads/env-1/thread-1",
        "updated_at" to now.toString()
      )
    )
    val alert = manager.activeNotifications.first { it.tag.startsWith("t3-agent-alert") }.notification
    assertEquals(listOf("Approve", "Deny"), alert.actions.map { it.title.toString() })
    AgentQuickActionReceiver().onReceive(context, shadowOf(alert.actions[0].actionIntent).savedIntent)
    val queued = AgentActionQueue.consumePending(context).single()
    assertEquals("approve", queued.kind)
    assertEquals("/threads/env-1/thread-1", queued.threadPath)
    assertTrue(queued.text.orEmpty().contains("req-approve-1"))
  }

  @Test
  fun shortYesNoInputShowsDirectButtonsAndLongInputUsesQuickPopup() {
    val now = System.currentTimeMillis()
    val yesNoPayload = """{"requestId":"req-yn","questions":[{"id":"q1","header":"Confirm","question":"Proceed now?","options":[{"label":"Yes","description":"","value":"Yes"},{"label":"No","description":"","value":"No"}],"multiSelect":false,"allowCustomAnswer":false}]}"""
    AgentNotifications.showcase(
      context,
      "t3code-preview",
      mapOf(
        "active" to "true",
        "activity_phase" to "waiting_for_input",
        "activity_path" to "/threads/env-1/thread-1",
        "activity_line_0" to "Input\tConfirm\tCurrentProjects",
        "activity_progress_done" to "2",
        "activity_progress_total" to "4",
        "input_payload" to yesNoPayload,
        "alert_id" to "alert-yn",
        "alert_group" to "env-1/thread-1",
        "alert_title" to "Confirm",
        "alert_body" to "Proceed now?",
        "alert_path" to "/threads/env-1/thread-1",
        "updated_at" to now.toString()
      )
    )
    val ynAlert = manager.activeNotifications.first { it.tag.startsWith("t3-agent-alert") }.notification
    assertEquals(listOf("Yes", "No"), ynAlert.actions.map { it.title.toString() })
    AgentQuickActionReceiver().onReceive(context, shadowOf(ynAlert.actions[0].actionIntent).savedIntent)
    val ynAction = AgentActionQueue.consumePending(context).single()
    assertEquals("user_input", ynAction.kind)
    assertTrue(ynAction.text.orEmpty().contains("\"q1\":\"Yes\""))

    val longPayload = """{"requestId":"req-long","questions":[{"id":"q1","header":"Strategy","question":"Which rollout strategy should we use?","options":[{"label":"Preview APK","description":"Installs side-by-side without replacing Play Store build.","value":"preview"},{"label":"Debug APK","description":"Requires Metro dev bundler.","value":"debug"}],"multiSelect":false,"allowCustomAnswer":true}]}"""
    AgentNotifications.showcase(
      context,
      "t3code-preview",
      mapOf(
        "active" to "true",
        "activity_phase" to "waiting_for_input",
        "activity_path" to "/threads/env-1/thread-2",
        "activity_line_0" to "Input\tStrategy\tCurrentProjects",
        "activity_progress_done" to "3",
        "activity_progress_total" to "4",
        "input_payload" to longPayload,
        "alert_id" to "alert-long",
        "alert_group" to "env-1/thread-2",
        "alert_title" to "Strategy",
        "alert_body" to "Which rollout strategy should we use?",
        "alert_path" to "/threads/env-1/thread-2",
        "updated_at" to (now + 1000).toString()
      )
    )
    val longAlert = manager.activeNotifications.first { it.tag == "t3-agent-alert-thread:env-1/thread-2" }.notification
    assertEquals(listOf("Quick popup"), longAlert.actions.map { it.title.toString() })
    val sheetIntent = shadowOf(longAlert.actions[0].actionIntent).savedIntent
    assertEquals(AgentQuickAnswerActivity::class.java.name, sheetIntent.component?.className)
  }

  @Test
  fun questionWithoutLiveProgressReusesMainActivityNotification() {
    val now = System.currentTimeMillis()
    val yesNoPayload = """{"requestId":"req-inline","questions":[{"id":"q1","header":"Confirm","question":"Continue without steps?","options":[{"label":"Yes","description":"","value":"Yes"},{"label":"No","description":"","value":"No"}],"multiSelect":false,"allowCustomAnswer":false}]}"""
    AgentNotifications.showcase(
      context,
      "t3code-preview",
      mapOf(
        "active" to "true",
        "activity_phase" to "waiting_for_input",
        "activity_path" to "/threads/env-1/thread-inline",
        "activity_line_0" to "Input\tInline test\tCurrentProjects",
        "input_payload" to yesNoPayload,
        "alert_id" to "alert-inline",
        "alert_group" to "env-1/thread-inline",
        "alert_title" to "Inline test",
        "alert_body" to "Continue without steps?",
        "alert_path" to "/threads/env-1/thread-inline",
        "updated_at" to now.toString()
      )
    )
    // No separate alert notification is posted when there is no live progress bar.
    assertTrue(manager.activeNotifications.none { it.tag?.startsWith("t3-agent-alert") == true })
  }

  @Test
  fun recommendedOptionIsPlacedFirstInDirectButtons() {
    val now = System.currentTimeMillis()
    val payload = """{"requestId":"req-rec","questions":[{"id":"q1","header":"Action","question":"How should we proceed?","options":[{"label":"Skip","description":"","value":"Skip"},{"label":"Run now (Recommended)","description":"","value":"Run now (Recommended)"}],"multiSelect":false,"allowCustomAnswer":false}]}"""
    AgentNotifications.showcase(
      context,
      "t3code-preview",
      mapOf(
        "active" to "true",
        "activity_phase" to "waiting_for_input",
        "activity_path" to "/threads/env-1/thread-rec",
        "activity_line_0" to "Input\tDeploy\tCurrentProjects",
        "activity_progress_done" to "1",
        "activity_progress_total" to "2",
        "input_payload" to payload,
        "alert_id" to "alert-rec",
        "alert_group" to "env-1/thread-rec",
        "alert_title" to "Deploy",
        "alert_body" to "How should we proceed?",
        "alert_path" to "/threads/env-1/thread-rec",
        "updated_at" to now.toString()
      )
    )
    val alert = manager.activeNotifications.first { it.tag == "t3-agent-alert-thread:env-1/thread-rec" }.notification
    assertEquals(listOf("Run now", "Skip"), alert.actions.map { it.title.toString() })
  }

  @Test
  fun multipleActiveThreadsPostPerThreadGroupedCardsWithSummary() {
    val now = System.currentTimeMillis()
    val threadsJson = """[
      {"path":"/threads/env-1/t1","title":"Workspace check","project":"CurrentProjects","status":"Input","phase":"waiting_for_input","detail":"Step 4/6 · Confirm","progressDone":3,"progressTotal":6},
      {"path":"/threads/env-1/t2","title":"Android Auto Support","project":"CurrentProjects","status":"Working","phase":"running","detail":"Building APK","progressDone":null,"progressTotal":null}
    ]"""
    AgentNotifications.showcase(
      context,
      "t3code-preview",
      mapOf(
        "active" to "true",
        "activity_phase" to "waiting_for_input",
        "activity_active_count" to "2",
        "activity_path" to "/threads/env-1/t1",
        "activity_line_0" to "Input\tWorkspace check\tCurrentProjects",
        "activity_line_1" to "Working\tAndroid Auto Support\tCurrentProjects",
        "activity_threads" to threadsJson,
        "updated_at" to now.toString()
      )
    )
    val secondary = manager.activeNotifications
      .first { it.tag == "t3-agent-activity-thread:/threads/env-1/t2" }.notification
    val summary = manager.activeNotifications
      .first { it.tag == "t3-agent-activity-summary" }.notification
    assertEquals("Android Auto Support", secondary.extras.getCharSequence(Notification.EXTRA_TITLE).toString())
    assertEquals(AgentActivityGrouping.ACTIVITY_GROUP, secondary.group)
    assertEquals(AgentActivityGrouping.ACTIVITY_GROUP, summary.group)
    assertTrue(summary.flags and Notification.FLAG_GROUP_SUMMARY != 0)

    // Dropping back to 1 thread cancels secondary and summary cleanly.
    AgentNotifications.showcase(
      context,
      "t3code-preview",
      mapOf(
        "active" to "true",
        "activity_phase" to "running",
        "activity_active_count" to "1",
        "activity_path" to "/threads/env-1/t2",
        "activity_line_0" to "Working\tAndroid Auto Support\tCurrentProjects",
        "updated_at" to (now + 1000).toString()
      )
    )
    assertTrue(manager.activeNotifications.none { it.tag == "t3-agent-activity-summary" })
    assertTrue(manager.activeNotifications.none { it.tag?.startsWith("t3-agent-activity-thread:") == true })
  }

  @Test
  fun foregroundAlertsAreSilentAndBackgroundAlertsUseAlertChannel() {
    val now = System.currentTimeMillis()
    lifecycle.currentState = Lifecycle.State.RESUMED
    AgentNotifications.showcase(
      context,
      "t3code-preview",
      mapOf(
        "alert_only" to "true",
        "alert_id" to "fg-1",
        "alert_group" to "[\"env-1\",\"t1\"]",
        "alert_title" to "Build done",
        "alert_body" to "Finished · CashbackPicker",
        "alert_path" to "/threads/env-1/t1",
        "updated_at" to now.toString()
      )
    )
    val fgAlert = manager.activeNotifications
      .single { it.tag == "t3-agent-alert-thread:[\"env-1\",\"t1\"]" }.notification
    if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
      assertEquals("agent-activity", fgAlert.channelId)
    } else {
      assertEquals(Notification.PRIORITY_LOW, fgAlert.priority)
      assertEquals(0, fgAlert.defaults)
    }
    assertTrue(fgAlert.flags and Notification.FLAG_ONLY_ALERT_ONCE != 0)

    lifecycle.currentState = Lifecycle.State.CREATED
    AgentNotifications.showcase(
      context,
      "t3code-preview",
      mapOf(
        "alert_only" to "true",
        "alert_id" to "bg-1",
        "alert_group" to "[\"env-1\",\"t2\"]",
        "alert_title" to "Build done",
        "alert_body" to "Finished · CashbackPicker",
        "alert_path" to "/threads/env-1/t2",
        "updated_at" to (now + 1000).toString()
      )
    )
    val bgAlert = manager.activeNotifications
      .single { it.tag == "t3-agent-alert-thread:[\"env-1\",\"t2\"]" }.notification
    if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
      assertEquals("agent-alerts", bgAlert.channelId)
    } else {
      assertEquals(Notification.PRIORITY_HIGH, bgAlert.priority)
    }
  }

  @Test
  fun liveChipPreservesMultiSessionCountsAcrossGroupedThreads() {
    val waitingMulti = ActivityPresentation(
      mapOf(
        "active" to "true",
        "activity_phase" to "waiting",
        "activity_active_count" to "3",
        "activity_attention_count" to "0",
        "activity_line_0" to "Waiting\tSync\tOpenEQ",
      ),
      active = true,
    )
    assertEquals("3 wait", waitingMulti.chip)

    val runningMulti = ActivityPresentation(
      mapOf(
        "active" to "true",
        "activity_phase" to "running",
        "activity_active_count" to "4",
        "activity_attention_count" to "0",
        "activity_line_0" to "Working\tDeploy\tOpenEQ",
      ),
      active = true,
    )
    assertEquals("4 live", runningMulti.chip)

    val summaryData = AgentActivityGrouping.buildSummaryPillData(
      threads = listOf(
        GroupedActivityThread("/threads/e/1", "Approve deploy", "OpenEQ", "Input", "waiting_for_input", "Input", null, null),
        GroupedActivityThread("/threads/e/2", "Build APK", "CashbackPicker", "Working", "running", "Working", null, null),
        GroupedActivityThread("/threads/e/3", "Watch sync", "CameraButton", "Waiting", "waiting", "Waiting", null, null),
      ),
      active = true,
      updatedAt = "1000",
    )
    val summaryPresentation = ActivityPresentation(summaryData, active = true)
    assertEquals("1! 1W", summaryPresentation.chip)
    assertEquals("1 needs input · 1 working · 1 waiting", summaryPresentation.summary)
    assertEquals("Needs input: Approve deploy", summaryData["activity_detail"])
  }
}
