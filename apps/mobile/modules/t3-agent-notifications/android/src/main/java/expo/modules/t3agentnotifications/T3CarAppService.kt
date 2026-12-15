package expo.modules.t3agentnotifications

import android.content.Intent
import android.content.pm.ApplicationInfo
import androidx.car.app.CarAppService
import androidx.car.app.CarContext
import androidx.car.app.Screen
import androidx.car.app.Session
import androidx.car.app.model.Action
import androidx.car.app.model.Header
import androidx.car.app.model.ItemList
import androidx.car.app.model.ListTemplate
import androidx.car.app.model.Row
import androidx.car.app.model.Tab
import androidx.car.app.model.TabContents
import androidx.car.app.model.TabTemplate
import androidx.car.app.model.Template
import androidx.car.app.validation.HostValidator
import androidx.car.app.versioning.CarAppApiLevels
import androidx.lifecycle.DefaultLifecycleObserver
import androidx.lifecycle.LifecycleOwner

class T3CarAppService : CarAppService() {
  override fun createHostValidator(): HostValidator {
    return if ((applicationInfo.flags and ApplicationInfo.FLAG_DEBUGGABLE) != 0) {
      HostValidator.ALLOW_ALL_HOSTS_VALIDATOR
    } else {
      HostValidator.Builder(applicationContext)
        .addAllowedHosts(androidx.car.app.R.array.hosts_allowlist_sample)
        .build()
    }
  }

  override fun onCreateSession(): Session = T3CarSession()
}

class T3CarSession : Session() {
  override fun onCreateScreen(intent: Intent): Screen = ThreadsListScreen(carContext)
}

internal class ThreadsListScreen(carContext: CarContext) : Screen(carContext) {
  companion object {
    const val TAB_ATTENTION = "attention"
    const val TAB_WORKING = "working"
    const val TAB_ALL = "all"
  }

  private var activeTabId: String? = null
  private var unsubscribe: (() -> Unit)? = null

  init {
    lifecycle.addObserver(object : DefaultLifecycleObserver {
      override fun onStart(owner: LifecycleOwner) {
        unsubscribe = CarThreadStore.addThreadListener { invalidate() }
      }

      override fun onStop(owner: LifecycleOwner) {
        unsubscribe?.invoke()
        unsubscribe = null
      }
    })
  }

  override fun onGetTemplate(): Template {
    val activeThreads = CarThreadStore.loadThreads(carContext)
      .filter { it.phase != "completed" && !it.status.equals("Done", ignoreCase = true) }

    val attentionThreads = activeThreads.filter { needsAttention(it) }
    val workingThreads = activeThreads.filter { !needsAttention(it) }
    val prioritizedAll = attentionThreads + workingThreads

    if (carContext.carAppApiLevel < CarAppApiLevels.LEVEL_6) {
      val header = Header.Builder()
        .setTitle("T3 Code")
        .setStartHeaderAction(Action.APP_ICON)
        .addEndHeaderAction(
          Action.Builder()
            .setTitle("Refresh")
            .setOnClickListener { invalidate() }
            .build()
        )
        .build()
      return ListTemplate.Builder()
        .setHeader(header)
        .setSingleList(buildThreadItemList(prioritizedAll, "No active T3 Code threads"))
        .build()
    }

    val currentTab = activeTabId ?: when {
      attentionThreads.isNotEmpty() -> TAB_ATTENTION
      workingThreads.isNotEmpty() -> TAB_WORKING
      else -> TAB_ALL
    }
    activeTabId = currentTab

    val (tabThreads, emptyMessage) = when (currentTab) {
      TAB_ATTENTION -> attentionThreads to "Nothing waiting on you"
      TAB_WORKING -> workingThreads to "No agents currently running"
      else -> prioritizedAll to "No active T3 Code threads"
    }

    val contentList = ListTemplate.Builder()
      .setSingleList(buildThreadItemList(tabThreads, emptyMessage))
      .build()

    val tabCallback = object : TabTemplate.TabCallback {
      override fun onTabSelected(tabContentId: String) {
        activeTabId = tabContentId
        invalidate()
      }
    }

    val attentionLabel = if (attentionThreads.isNotEmpty()) {
      "Needs You (${attentionThreads.size})"
    } else {
      "Needs You"
    }
    val workingLabel = if (workingThreads.isNotEmpty()) {
      "Working (${workingThreads.size})"
    } else {
      "Working"
    }

    return TabTemplate.Builder(tabCallback)
      .setHeaderAction(Action.APP_ICON)
      .addTab(
        Tab.Builder()
          .setTitle(attentionLabel)
          .setIcon(T3CarIcons.tabAttention(carContext))
          .setContentId(TAB_ATTENTION)
          .build()
      )
      .addTab(
        Tab.Builder()
          .setTitle(workingLabel)
          .setIcon(T3CarIcons.tabWorking(carContext))
          .setContentId(TAB_WORKING)
          .build()
      )
      .addTab(
        Tab.Builder()
          .setTitle("All Active")
          .setIcon(T3CarIcons.tabAll(carContext))
          .setContentId(TAB_ALL)
          .build()
      )
      .setActiveTabContentId(currentTab)
      .setTabContents(TabContents.Builder(contentList).build())
      .build()
  }

  private fun needsAttention(thread: CarThreadSummary): Boolean =
    thread.phase == "waiting_for_approval" ||
      thread.phase == "waiting_for_input" ||
      thread.phase == "error" ||
      thread.phase == "failed"

  private fun buildThreadItemList(
    threads: List<CarThreadSummary>,
    emptyMessage: String
  ): ItemList {
    val listBuilder = ItemList.Builder()
      .setNoItemsMessage(emptyMessage)
    threads.take(6).forEach { thread ->
      val subtitle = listOf(thread.status, thread.project)
        .filter { it.isNotBlank() }
        .joinToString(" · ")
      val rowBuilder = Row.Builder()
        .setTitle(thread.title)
        .setImage(T3CarIcons.forThread(carContext, thread), Row.IMAGE_TYPE_SMALL)
        .setOnClickListener {
          screenManager.push(ThreadDetailScreen(carContext, thread))
        }
      if (subtitle.isNotBlank()) rowBuilder.addText(subtitle)
      if (thread.detail.isNotBlank() && thread.detail != thread.status) {
        rowBuilder.addText(thread.detail)
      }
      listBuilder.addItem(rowBuilder.build())
    }
    return listBuilder.build()
  }
}
