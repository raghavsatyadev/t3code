import { runAtomCommand } from "@t3tools/client-runtime/state/runtime";
import {
  type EnvironmentId,
  RuntimeRequestId,
  type ThreadId,
} from "@t3tools/contracts/baseSchemas";

import { appAtomRegistry } from "../../state/atom-registry";
import { environmentThreadDetails, threadEnvironment } from "../../state/threads";
import type { AndroidAgentActionEvent } from "./androidNotifications";

export type PendingNotificationRequest =
  | {
      readonly kind: "approval";
      readonly requestId: string;
      readonly detail: string;
    }
  | {
      readonly kind: "user_input";
      readonly requestId: string;
      readonly detail: string;
      readonly inputPayloadJson: string;
    };

export function extractPendingNotificationRequest(
  environmentId: EnvironmentId,
  threadId: ThreadId,
): PendingNotificationRequest | null {
  try {
    const pending = appAtomRegistry.get(
      environmentThreadDetails.pendingRequestsAtom({ environmentId, threadId }),
    );
    if (!pending) return null;

    const approval = pending.approvals.find((a) => a.responseCapability === "live");
    if (approval) {
      const detail =
        (typeof approval.detail === "string" && approval.detail.trim()) ||
        (typeof approval.reason === "string" && approval.reason.trim()) ||
        "Approval needed";
      return {
        kind: "approval",
        requestId: String(approval.requestId),
        detail,
      };
    }

    const userInput = pending.userInputs.find(
      (u) => u.responseCapability !== "not_resumable" && u.questions.length > 0,
    );
    const firstQuestion = userInput?.questions[0];
    if (userInput && firstQuestion) {
      const serialized = JSON.stringify({
        requestId: String(userInput.requestId),
        questions: userInput.questions.map((q) => ({
          id: q.id,
          header: q.header ?? "",
          question: q.question,
          options: q.options.map((opt) => ({
            label: opt.label,
            description: opt.description ?? "",
            value: opt.value ?? opt.label,
          })),
          multiSelect: Boolean(q.multiSelect),
          allowCustomAnswer: q.allowCustomAnswer !== false,
        })),
      });
      return {
        kind: "user_input",
        requestId: String(userInput.requestId),
        detail: firstQuestion.question,
        inputPayloadJson: serialized,
      };
    }
  } catch (error) {
    console.warn("[android-auto] pending request read failed", error);
  }
  return null;
}

export function dispatchQuickInputAction(
  event: AndroidAgentActionEvent,
  parsed: { readonly environmentId: EnvironmentId; readonly threadId: ThreadId },
  navigate: (href: string) => void,
): boolean {
  if (event.kind === "approve" || event.kind === "deny") {
    let requestId: string | null = null;
    if (event.text) {
      try {
        const parsedJson = JSON.parse(event.text) as { readonly requestId?: unknown };
        if (typeof parsedJson.requestId === "string" && parsedJson.requestId.trim().length > 0) {
          requestId = parsedJson.requestId.trim();
        }
      } catch {
        // Fall back to reading current pending approval below.
      }
    }
    if (!requestId) {
      const pending = appAtomRegistry.get(environmentThreadDetails.pendingRequestsAtom(parsed));
      const liveApproval = pending?.approvals.find((a) => a.responseCapability === "live");
      requestId = liveApproval ? String(liveApproval.requestId) : null;
    }
    if (!requestId) {
      navigate(event.threadPath);
      return true;
    }
    void runAtomCommand(
      appAtomRegistry,
      threadEnvironment.respondToApproval,
      {
        environmentId: parsed.environmentId,
        input: {
          threadId: parsed.threadId,
          requestId: RuntimeRequestId.make(requestId),
          decision: event.kind === "approve" ? "accept" : "decline",
        },
      },
      {
        label: "android notification approval",
        reportFailure: false,
        reportDefect: false,
      },
    ).catch((error: unknown) => {
      console.warn("[android-auto] approval response failed", error);
    });
    return true;
  }

  if (event.kind === "user_input" && event.text) {
    try {
      const parsedJson = JSON.parse(event.text) as {
        readonly requestId?: unknown;
        readonly answers?: unknown;
      };
      if (
        typeof parsedJson.requestId !== "string" ||
        parsedJson.requestId.trim().length === 0 ||
        !parsedJson.answers ||
        typeof parsedJson.answers !== "object"
      ) {
        return true;
      }
      void runAtomCommand(
        appAtomRegistry,
        threadEnvironment.respondToUserInput,
        {
          environmentId: parsed.environmentId,
          input: {
            threadId: parsed.threadId,
            requestId: RuntimeRequestId.make(parsedJson.requestId.trim()),
            answers: parsedJson.answers as Record<string, string | ReadonlyArray<string>>,
          },
        },
        {
          label: "android notification user input",
          reportFailure: false,
          reportDefect: false,
        },
      ).catch((error: unknown) => {
        console.warn("[android-auto] user input response failed", error);
      });
    } catch (error) {
      console.warn("[android-auto] invalid user_input action payload", error);
    }
    return true;
  }

  return false;
}
