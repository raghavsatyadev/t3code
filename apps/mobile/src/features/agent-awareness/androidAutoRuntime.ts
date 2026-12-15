import { CommandId, EnvironmentId, MessageId, ThreadId } from "@t3tools/contracts";
import { AppState, Platform } from "react-native";

import { uuidv4 } from "../../lib/uuid";
import { appAtomRegistry } from "../../state/atom-registry";
import { enqueueThreadOutboxMessage } from "../../state/thread-outbox";
import { steadyNavigationThreadShellsAtom } from "../../state/threads";
import {
  consumePendingAndroidAutoActions,
  showAndroidShowcaseAgentActivity,
  subscribeAndroidAutoActions,
  syncAndroidAutoThreads,
  type AndroidAutoActionEvent,
  type AndroidAutoThreadSummary,
} from "./androidNotifications";

function parseThreadPath(
  path: string,
): { readonly environmentId: EnvironmentId; readonly threadId: ThreadId } | null {
  const parts = path.split("/").filter(Boolean);
  if (parts.length !== 3 || parts[0] !== "threads") return null;
  const environmentId = parts[1];
  const threadId = parts[2];
  if (!environmentId || !threadId) return null;
  return {
    environmentId: EnvironmentId.make(environmentId),
    threadId: ThreadId.make(threadId),
  };
}

function summarizeThread(thread: Record<string, unknown>): AndroidAutoThreadSummary | null {
  const environmentId = typeof thread.environmentId === "string" ? thread.environmentId : null;
  const id = typeof thread.id === "string" ? thread.id : null;
  if (!environmentId || !id) return null;
  const title =
    typeof thread.title === "string" && thread.title.trim().length > 0
      ? thread.title.trim()
      : "Untitled thread";
  const project =
    typeof thread.projectName === "string"
      ? thread.projectName
      : typeof thread.projectTitle === "string"
        ? thread.projectTitle
        : "";
  const hasPendingApproval = Boolean(thread.hasPendingApproval);
  const hasPendingInput = Boolean(thread.hasPendingUserInput);
  const isRunning = Boolean(thread.isRunning || thread.activeTurnId);
  const phase = hasPendingApproval
    ? "waiting_for_approval"
    : hasPendingInput
      ? "waiting_for_input"
      : isRunning
        ? "running"
        : "completed";
  const status = hasPendingApproval
    ? "Approval"
    : hasPendingInput
      ? "Input"
      : isRunning
        ? "Working"
        : "Done";
  const updatedAtRaw = thread.updatedAt ?? thread.lastInteractionAt;
  const updatedAt =
    typeof updatedAtRaw === "number"
      ? updatedAtRaw
      : typeof updatedAtRaw === "string"
        ? Date.parse(updatedAtRaw) || Date.now()
        : Date.now();
  return {
    path: `/threads/${environmentId}/${id}`,
    title,
    project,
    status,
    phase,
    detail: status,
    updatedAt,
  };
}

/**
 * Syncs live thread summaries to Android Auto's CarThreadStore and dispatches
 * hands-free voice replies and approval actions from Android Auto.
 */
export function installAndroidAutoRuntime(navigate: (href: string) => void): () => void {
  if (Platform.OS !== "android") return () => {};

  const handledIds = new Set<string>();

  const handleAction = (event: AndroidAutoActionEvent): void => {
    if (handledIds.has(event.id)) return;
    handledIds.add(event.id);
    const parsed = parseThreadPath(event.threadPath);
    if (!parsed) return;
    if (event.kind === "reply" && event.text && event.text.trim().length > 0) {
      void enqueueThreadOutboxMessage({
        environmentId: parsed.environmentId,
        threadId: parsed.threadId,
        messageId: MessageId.make(uuidv4()),
        commandId: CommandId.make(uuidv4()),
        text: event.text.trim(),
        attachments: [],
        dispatchMode: "queue",
        createdAt: new Date().toISOString(),
      }).catch((error: unknown) => {
        console.warn("[android-auto] failed to enqueue voice reply", error);
      });
      return;
    }
    if (event.kind === "approve" || event.kind === "deny") {
      navigate(event.threadPath);
    }
  };

  const drainPending = (): void => {
    for (const action of consumePendingAndroidAutoActions()) {
      handleAction(action);
    }
  };

  const previousPhaseByPath = new Map<string, string>();
  let lastActivitySignature = "";

  const mirrorLocalNotification = (summaries: ReadonlyArray<AndroidAutoThreadSummary>): void => {
    const activeThreads = summaries.filter(
      (t) =>
        t.phase === "running" ||
        t.phase === "waiting_for_approval" ||
        t.phase === "waiting_for_input",
    );
    const newlySettled = summaries.find((t) => {
      const prev = previousPhaseByPath.get(t.path);
      return (
        prev !== undefined &&
        prev !== t.phase &&
        (t.phase === "completed" ||
          t.phase === "waiting_for_approval" ||
          t.phase === "waiting_for_input")
      );
    });
    for (const t of summaries) {
      previousPhaseByPath.set(t.path, t.phase);
    }
    const visibleRows = activeThreads.length > 0 ? activeThreads.slice(0, 5) : newlySettled ? [newlySettled] : [];
    if (visibleRows.length === 0) return;

    const hero = visibleRows[0]!;
    const attentionCount = activeThreads.filter(
      (t) => t.phase === "waiting_for_approval" || t.phase === "waiting_for_input",
    ).length;
    const isActive = activeThreads.length > 0;
    const signature = [
      isActive ? "1" : "0",
      hero.path,
      hero.phase,
      hero.title,
      String(activeThreads.length),
      newlySettled ? `${newlySettled.path}:${newlySettled.phase}` : "",
    ].join("|");
    if (signature === lastActivitySignature) return;
    lastActivitySignature = signature;

    const payload: Record<string, string> = {
      active: String(isActive),
      activity_phase: hero.phase,
      activity_active_count: String(activeThreads.length),
      activity_attention_count: String(attentionCount),
      activity_path: hero.path,
      updated_at: String(Date.now()),
    };
    visibleRows.forEach((row, index) => {
      payload[`activity_line_${index}`] = `${row.status}\t${row.title}\t${row.project}`;
    });
    if (newlySettled) {
      payload.alert_id = `local:${newlySettled.path}:${newlySettled.phase}:${Date.now()}`;
      payload.alert_group = newlySettled.path.replace(/^\/threads\//, "");
      payload.alert_title = newlySettled.title;
      payload.alert_body =
        newlySettled.phase === "waiting_for_approval"
          ? `Approval needed · ${newlySettled.project}`
          : newlySettled.phase === "waiting_for_input"
            ? `Question for you · ${newlySettled.project}`
            : `Finished · ${newlySettled.project}`;
      payload.alert_path = newlySettled.path;
    }
    showAndroidShowcaseAgentActivity(payload);
  };

  const pushThreads = (rawThreads: ReadonlyArray<unknown>): void => {
    const summaries: Array<AndroidAutoThreadSummary> = [];
    for (const item of rawThreads) {
      if (item && typeof item === "object") {
        const summary = summarizeThread(item as Record<string, unknown>);
        if (summary) summaries.push(summary);
      }
      if (summaries.length >= 12) break;
    }
    syncAndroidAutoThreads(summaries);
    mirrorLocalNotification(summaries);
  };

  const unsubscribeThreads = appAtomRegistry.subscribe(
    steadyNavigationThreadShellsAtom,
    (threads) => {
      if (Array.isArray(threads)) {
        pushThreads(threads);
      }
    },
    { immediate: true },
  );
  const unsubscribeActions = subscribeAndroidAutoActions(handleAction);
  const appStateSub = AppState.addEventListener("change", (state) => {
    if (state === "active") drainPending();
  });
  drainPending();

  return () => {
    unsubscribeThreads();
    unsubscribeActions();
    appStateSub.remove();
  };
}
