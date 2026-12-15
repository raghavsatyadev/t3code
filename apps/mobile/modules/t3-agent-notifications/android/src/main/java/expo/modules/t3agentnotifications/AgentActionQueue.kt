package expo.modules.t3agentnotifications

import android.content.Context
import org.json.JSONArray
import org.json.JSONObject
import java.util.concurrent.CopyOnWriteArrayList

data class AgentActionEvent(
  val id: String,
  val kind: String,
  val threadPath: String,
  val text: String?,
  val createdAt: Long
)

/**
 * SharedPreferences-backed pending action queue bridging native notification
 * actions (approve, deny, user_input) to the JS runtime.
 */
object AgentActionQueue {
  private const val PREFS = "t3-agent-actions"
  private const val KEY_PENDING_ACTIONS = "pending_actions_json"
  private const val MAX_PENDING_ACTIONS = 32

  private val listeners = CopyOnWriteArrayList<(AgentActionEvent) -> Unit>()

  fun addListener(listener: (AgentActionEvent) -> Unit): () -> Unit {
    listeners.add(listener)
    return { listeners.remove(listener) }
  }

  @Synchronized
  fun enqueue(
    context: Context,
    kind: String,
    threadPath: String,
    text: String? = null,
    now: Long = System.currentTimeMillis()
  ): AgentActionEvent {
    val event = AgentActionEvent(
      id = "$kind:$threadPath:$now",
      kind = kind,
      threadPath = threadPath,
      text = text?.trim()?.take(4000),
      createdAt = now
    )
    val current = loadPending(context).takeLast(MAX_PENDING_ACTIONS - 1) + event
    savePending(context, current)
    listeners.forEach { it(event) }
    return event
  }

  @Synchronized
  fun consumePending(context: Context): List<AgentActionEvent> {
    val actions = loadPending(context)
    if (actions.isNotEmpty()) {
      context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
        .edit().remove(KEY_PENDING_ACTIONS).apply()
    }
    return actions
  }

  @Synchronized
  fun clear(context: Context) {
    context.getSharedPreferences(PREFS, Context.MODE_PRIVATE).edit().clear().apply()
  }

  private fun loadPending(context: Context): List<AgentActionEvent> {
    val raw = context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
      .getString(KEY_PENDING_ACTIONS, null) ?: return emptyList()
    return try {
      val array = JSONArray(raw)
      buildList(array.length()) {
        for (i in 0 until array.length()) {
          val obj = array.optJSONObject(i) ?: continue
          val id = obj.optString("id").takeIf { it.isNotBlank() } ?: continue
          val kind = obj.optString("kind").takeIf { it.isNotBlank() } ?: continue
          val threadPath = obj.optString("threadPath").takeIf { it.startsWith("/threads/") } ?: continue
          val text = if (obj.isNull("text")) null else obj.optString("text")
          add(AgentActionEvent(id, kind, threadPath, text, obj.optLong("createdAt", 0L)))
        }
      }
    } catch (_: Exception) {
      emptyList()
    }
  }

  private fun savePending(context: Context, actions: List<AgentActionEvent>) {
    val array = JSONArray()
    actions.forEach { action ->
      array.put(
        JSONObject()
          .put("id", action.id)
          .put("kind", action.kind)
          .put("threadPath", action.threadPath)
          .put("text", action.text)
          .put("createdAt", action.createdAt)
      )
    }
    context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
      .edit().putString(KEY_PENDING_ACTIONS, array.toString()).apply()
  }
}
