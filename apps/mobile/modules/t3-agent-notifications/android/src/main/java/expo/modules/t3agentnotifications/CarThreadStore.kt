package expo.modules.t3agentnotifications

import android.content.Context
import org.json.JSONArray
import org.json.JSONObject
import java.util.concurrent.CopyOnWriteArrayList

data class CarThreadSummary(
  val path: String,
  val title: String,
  val project: String,
  val status: String,
  val phase: String,
  val detail: String,
  val updatedAt: Long,
  val requestId: String? = null,
  val inputPayload: String? = null
)

data class AutoActionEvent(
  val id: String,
  val kind: String,
  val threadPath: String,
  val text: String?,
  val createdAt: Long
)

/**
 * Shared thread snapshot and pending-action queue bridging FCM/JS state with
 * Android Auto notifications and [T3CarAppService].
 */
object CarThreadStore {
  private const val PREFS = "t3-android-auto"
  private const val KEY_THREADS = "threads_json"
  private const val KEY_PENDING_ACTIONS = "pending_actions_json"
  private const val MAX_THREADS = 12
  private const val MAX_PENDING_ACTIONS = 32

  private val threadListeners = CopyOnWriteArrayList<() -> Unit>()
  private val actionListeners = CopyOnWriteArrayList<(AutoActionEvent) -> Unit>()

  fun addThreadListener(listener: () -> Unit): () -> Unit {
    threadListeners.add(listener)
    return { threadListeners.remove(listener) }
  }

  fun addActionListener(listener: (AutoActionEvent) -> Unit): () -> Unit {
    actionListeners.add(listener)
    return { actionListeners.remove(listener) }
  }

  @Synchronized
  fun replaceFromJson(context: Context, json: String) {
    val parsed = parseThreads(json).take(MAX_THREADS)
    saveThreads(context, parsed)
    notifyThreadsChanged()
  }

  @Synchronized
  fun updateFromPush(context: Context, data: Map<String, String>, updatedAt: Long) {
    val rows = activityRows(data)
    val phase = data["activity_phase"].orEmpty()
    val detail = data["activity_detail"]?.trim().orEmpty()
    val existing = loadThreads(context).associateBy { it.path }.toMutableMap()
    val primaryPath = data["activity_path"]?.takeIf { it.startsWith("/threads/") }
    if (rows.isNotEmpty() && primaryPath != null) {
      val hero = rows.first()
      existing[primaryPath] = CarThreadSummary(
        path = primaryPath,
        title = hero.title,
        project = hero.project,
        status = hero.status,
        phase = phase,
        detail = detail.ifBlank { hero.status },
        updatedAt = updatedAt,
        requestId = data[AgentQuickInput.KEY_REQUEST_ID]?.takeIf { it.isNotBlank() },
        inputPayload = data[AgentQuickInput.KEY_INPUT_PAYLOAD]?.takeIf { it.isNotBlank() }
      )
    }
    val alertPath = data["alert_path"]?.takeIf { it.startsWith("/threads/") }
    val alertTitle = data["alert_title"]?.trim().orEmpty()
    val alertBody = data["alert_body"]?.trim().orEmpty()
    if (alertPath != null && alertTitle.isNotEmpty()) {
      val prev = existing[alertPath]
      existing[alertPath] = CarThreadSummary(
        path = alertPath,
        title = alertTitle.take(120),
        project = prev?.project.orEmpty(),
        status = prev?.status?.ifBlank { "Update" } ?: "Update",
        phase = prev?.phase.orEmpty(),
        detail = alertBody.take(240),
        updatedAt = updatedAt,
        requestId = data[AgentQuickInput.KEY_REQUEST_ID]?.takeIf { it.isNotBlank() } ?: prev?.requestId,
        inputPayload = data[AgentQuickInput.KEY_INPUT_PAYLOAD]?.takeIf { it.isNotBlank() } ?: prev?.inputPayload
      )
    }
    val sorted = existing.values.sortedByDescending { it.updatedAt }.take(MAX_THREADS)
    saveThreads(context, sorted)
    notifyThreadsChanged()
  }

  @Synchronized
  fun loadThreads(context: Context): List<CarThreadSummary> {
    val raw = context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
      .getString(KEY_THREADS, null) ?: return emptyList()
    return parseThreads(raw)
  }

  @Synchronized
  fun enqueueAction(
    context: Context,
    kind: String,
    threadPath: String,
    text: String? = null,
    now: Long = System.currentTimeMillis()
  ): AutoActionEvent {
    val queued = AgentActionQueue.enqueue(context, kind, threadPath, text, now)
    val event = AutoActionEvent(
      id = queued.id,
      kind = queued.kind,
      threadPath = queued.threadPath,
      text = queued.text,
      createdAt = queued.createdAt
    )
    actionListeners.forEach { it(event) }
    return event
  }

  @Synchronized
  fun consumePendingActions(context: Context): List<AutoActionEvent> =
    AgentActionQueue.consumePending(context).map { queued ->
      AutoActionEvent(
        id = queued.id,
        kind = queued.kind,
        threadPath = queued.threadPath,
        text = queued.text,
        createdAt = queued.createdAt
      )
    }

  @Synchronized
  fun clear(context: Context) {
    AgentActionQueue.clear(context)
    context.getSharedPreferences(PREFS, Context.MODE_PRIVATE).edit().clear().apply()
    notifyThreadsChanged()
  }

  private fun notifyThreadsChanged() {
    threadListeners.forEach { it() }
  }

  private fun saveThreads(context: Context, threads: List<CarThreadSummary>) {
    val array = JSONArray()
    threads.forEach { thread ->
      array.put(
        JSONObject()
          .put("path", thread.path)
          .put("title", thread.title)
          .put("project", thread.project)
          .put("status", thread.status)
          .put("phase", thread.phase)
          .put("detail", thread.detail)
          .put("updatedAt", thread.updatedAt)
          .put("requestId", thread.requestId ?: JSONObject.NULL)
          .put("inputPayload", thread.inputPayload ?: JSONObject.NULL)
      )
    }
    context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
      .edit().putString(KEY_THREADS, array.toString()).apply()
  }

  private fun parseThreads(raw: String): List<CarThreadSummary> = try {
    val array = JSONArray(raw)
    buildList(array.length()) {
      for (i in 0 until array.length()) {
        val obj = array.optJSONObject(i) ?: continue
        val path = obj.optString("path").takeIf { it.startsWith("/threads/") } ?: continue
        val title = obj.optString("title").trim().takeIf { it.isNotEmpty() } ?: continue
        add(
          CarThreadSummary(
            path = path,
            title = title.take(120),
            project = obj.optString("project").trim().take(120),
            status = obj.optString("status").trim().take(40),
            phase = obj.optString("phase").trim().take(40),
            detail = obj.optString("detail").trim().take(240),
            updatedAt = obj.optLong("updatedAt", 0L),
            requestId = if (obj.isNull("requestId")) null else obj.optString("requestId").takeIf { it.isNotBlank() },
            inputPayload = if (obj.isNull("inputPayload")) null else obj.optString("inputPayload").takeIf { it.isNotBlank() }
          )
        )
      }
    }
  } catch (_: Exception) {
    emptyList()
  }

  private fun loadPendingActions(context: Context): List<AutoActionEvent> {
    val raw = context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
      .getString(KEY_PENDING_ACTIONS, null) ?: return emptyList()
    return try {
      val array = JSONArray(raw)
      buildList(array.length()) {
        for (i in 0 until array.length()) {
          val obj = array.optJSONObject(i) ?: continue
          val id = obj.optString("id").takeIf { it.isNotEmpty() } ?: continue
          val kind = obj.optString("kind").takeIf { it.isNotEmpty() } ?: continue
          val path = obj.optString("threadPath").takeIf { it.startsWith("/threads/") } ?: continue
          val text = if (obj.isNull("text")) null else obj.optString("text")
          add(AutoActionEvent(id, kind, path, text, obj.optLong("createdAt", 0L)))
        }
      }
    } catch (_: Exception) {
      emptyList()
    }
  }

  private fun savePendingActions(context: Context, actions: List<AutoActionEvent>) {
    val array = JSONArray()
    actions.forEach { action ->
      array.put(
        JSONObject()
          .put("id", action.id)
          .put("kind", action.kind)
          .put("threadPath", action.threadPath)
          .put("text", action.text ?: JSONObject.NULL)
          .put("createdAt", action.createdAt)
      )
    }
    context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
      .edit().putString(KEY_PENDING_ACTIONS, array.toString()).apply()
  }
}
