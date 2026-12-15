package expo.modules.t3agentnotifications

import android.content.Intent
import android.content.pm.ApplicationInfo
import androidx.car.app.CarAppService
import androidx.car.app.CarContext
import androidx.car.app.CarToast
import androidx.car.app.Screen
import androidx.car.app.Session
import androidx.car.app.model.Action
import androidx.car.app.model.Header
import androidx.car.app.model.ItemList
import androidx.car.app.model.ListTemplate
import androidx.car.app.model.Pane
import androidx.car.app.model.PaneTemplate
import androidx.car.app.model.Row
import androidx.car.app.model.Template
import androidx.car.app.validation.HostValidator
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
    val threads = CarThreadStore.loadThreads(carContext)
    val listBuilder = ItemList.Builder()
      .setNoItemsMessage("No recent T3 Code threads")
    threads.take(6).forEach { thread ->
      val subtitle = listOf(thread.status, thread.project)
        .filter { it.isNotBlank() }
        .joinToString(" · ")
      val rowBuilder = Row.Builder()
        .setTitle(thread.title)
        .setOnClickListener {
          screenManager.push(ThreadDetailScreen(carContext, thread))
        }
      if (subtitle.isNotBlank()) rowBuilder.addText(subtitle)
      if (thread.detail.isNotBlank() && thread.detail != thread.status) {
        rowBuilder.addText(thread.detail)
      }
      listBuilder.addItem(rowBuilder.build())
    }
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
      .setSingleList(listBuilder.build())
      .build()
  }
}

internal class ThreadDetailScreen(
  carContext: CarContext,
  private val initialThread: CarThreadSummary
) : Screen(carContext) {
  private var statusOverride: String? = null

  override fun onGetTemplate(): Template {
    val thread = CarThreadStore.loadThreads(carContext)
      .firstOrNull { it.path == initialThread.path }
      ?: initialThread
    val paneBuilder = Pane.Builder()
    val statusLine = statusOverride ?: listOf(thread.status, thread.project)
      .filter { it.isNotBlank() }
      .joinToString(" · ")
      .ifBlank { "Active thread" }
    paneBuilder.addRow(
      Row.Builder()
        .setTitle(statusLine)
        .apply {
          if (thread.detail.isNotBlank()) addText(thread.detail)
        }
        .build()
    )
    if (thread.phase == "waiting_for_approval" && statusOverride == null) {
      paneBuilder.addAction(
        Action.Builder()
          .setTitle("Approve")
          .setOnClickListener {
            CarThreadStore.enqueueAction(carContext, "approve", thread.path)
            statusOverride = "Approval sent"
            CarToast.makeText(carContext, "Approval sent", CarToast.LENGTH_SHORT).show()
            invalidate()
          }
          .build()
      )
      paneBuilder.addAction(
        Action.Builder()
          .setTitle("Deny")
          .setOnClickListener {
            CarThreadStore.enqueueAction(carContext, "deny", thread.path)
            statusOverride = "Denial sent"
            CarToast.makeText(carContext, "Denial sent", CarToast.LENGTH_SHORT).show()
            invalidate()
          }
          .build()
      )
    }
    val header = Header.Builder()
      .setTitle(thread.title)
      .setStartHeaderAction(Action.BACK)
      .build()
    return PaneTemplate.Builder(paneBuilder.build())
      .setHeader(header)
      .build()
  }
}
