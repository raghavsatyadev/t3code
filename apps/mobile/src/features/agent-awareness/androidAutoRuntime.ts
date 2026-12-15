import { CommandId, MessageId } from "@t3tools/contracts";

import { uuidv4 } from "../../lib/uuid";
import { enqueueThreadOutboxMessage } from "../../state/thread-outbox";
import { installAndroidNotificationRuntime } from "./androidNotificationRuntime";
import { syncAndroidAutoThreads } from "./androidNotifications";

/**
 * Installs the Android notification runtime plus Android Auto thread syncing
 * and hands-free voice reply dispatch.
 */
export function installAndroidAutoRuntime(navigate: (href: string) => void): () => void {
  return installAndroidNotificationRuntime(navigate, {
    onThreadsUpdated: (summaries) => {
      syncAndroidAutoThreads(summaries);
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
