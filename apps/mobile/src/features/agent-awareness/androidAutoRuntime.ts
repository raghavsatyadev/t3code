import { CommandId, MessageId } from "@t3tools/contracts/baseSchemas";

import { uuidv4 } from "../../lib/uuid";
import { enqueueThreadOutboxMessage } from "../../state/thread-outbox";
import { installAndroidNotificationRuntime, parseThreadPath } from "./androidNotificationRuntime";
import { syncAndroidAutoThreads } from "./androidNotifications";
import { extractPendingNotificationRequest } from "./androidQuickInputBridge";

/**
 * Installs the Android notification runtime plus Android Auto thread syncing
 * (including pending approval/input payloads) and hands-free voice reply dispatch.
 */
export function installAndroidAutoRuntime(navigate: (href: string) => void): () => void {
  return installAndroidNotificationRuntime(navigate, {
    onThreadsUpdated: (summaries) => {
      syncAndroidAutoThreads(
        summaries
          .filter((summary) => summary.phase !== "completed")
          .map((summary) => {
            const parsed = parseThreadPath(summary.path);
            const pending =
              parsed &&
              (summary.phase === "waiting_for_approval" || summary.phase === "waiting_for_input")
                ? extractPendingNotificationRequest(parsed.environmentId, parsed.threadId)
                : null;
            return {
              ...summary,
              detail: pending?.detail ?? summary.detail,
              requestId: pending?.requestId ?? null,
              inputPayload: pending?.kind === "user_input" ? pending.inputPayloadJson : null,
            };
          }),
      );
    },
    onAction: (event, parsed) => {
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
        return true;
      }
      return false;
    },
  });
}
