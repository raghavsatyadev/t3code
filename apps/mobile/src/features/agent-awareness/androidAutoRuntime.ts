import { CommandId, EnvironmentId, MessageId, ThreadId } from "@t3tools/contracts";
import { AppState, Platform } from "react-native";

import { uuidv4 } from "../../lib/uuid";
import { appAtomRegistry } from "../../state/atom-registry";
import { enqueueThreadOutboxMessage } from "../../state/thread-outbox";
import { steadyNavigationThreadShellsAtom } from "../../state/threads";
import {
  consumePendingAndroidAutoActions,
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
