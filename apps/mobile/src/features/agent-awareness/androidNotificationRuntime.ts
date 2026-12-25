import type { EnvironmentThreadShell } from "@t3tools/client-runtime/state/models";
import { EnvironmentId, ThreadId } from "@t3tools/contracts/baseSchemas";
import { backgroundWorkHoldsCompletion } from "@t3tools/shared/orchestrationV2PendingBackgroundWork";
import * as Option from "effect/Option";
import * as AsyncResult from "effect/reactivity/AsyncResult";
import { getMessages, msg } from "gt-react-native";
import { Alert, AppState, Platform } from "react-native";

import { appAtomRegistry } from "../../state/atom-registry";
import { environmentProjects } from "../../state/projects";
import {
  environmentThreadDetails,
  environmentThreadShells,
  environmentThreads,
} from "../../state/threads";
import {
  canPostAndroidLiveUpdates,
  consumePendingAndroidAgentActions,
  openAndroidLiveUpdateSettings,
  rearmAndroidAgentActivity,
  showAndroidShowcaseAgentActivity,
  subscribeAndroidAgentActions,
  supportsAndroidLiveUpdateSettings,
  type AndroidAgentActionEvent,
} from "./androidNotifications";
import {
  dispatchQuickInputAction,
  extractPendingNotificationRequest,
  type PendingNotificationRequest,
} from "./androidQuickInputBridge";
import {
  compareAndroidThreads,
  findNewlySettled,
  isActivePhase,
  type AndroidThreadState,
} from "./androidThreadOrder";

export interface AndroidNotificationThreadSummary extends AndroidThreadState {
  readonly title: string;
  readonly project: string;
  readonly status: string;
  readonly detail: string;
  readonly latestRunId: string | null;
}

export function parseThreadPath(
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

function resolveProjectName(thread: EnvironmentThreadShell): string {
  try {
    const project = appAtomRegistry.get(
      environmentProjects.projectAtom({
        environmentId: thread.environmentId,
        projectId: thread.projectId,
      }),
    ) as { readonly title?: unknown; readonly name?: unknown } | null | undefined;
    const raw =
      typeof project?.title === "string" && project.title.trim().length > 0
        ? project.title.trim()
        : typeof project?.name === "string" && project.name.trim().length > 0
          ? project.name.trim()
          : null;
    if (raw) return raw;
  } catch {
    // Fall back to branch or default label.
  }
  return thread.branch?.trim() || "T3 Code";
}

function summarizeThread(thread: EnvironmentThreadShell): AndroidNotificationThreadSummary {
  const title = thread.title.trim().length > 0 ? thread.title.trim() : "Untitled thread";
  const project = resolveProjectName(thread);
  const runtimeStatus = thread.runtime?.status;
  const latestRunStatus = thread.latestRun?.status;
  const needsApproval = thread.hasPendingApprovals || thread.pendingSubagentRequest === "approval";
  const needsInput = thread.hasPendingUserInput || thread.pendingSubagentRequest === "user_input";
  const isBlockedOnWait = runtimeStatus === "running" && thread.blockedOnThreadWait === true;
  const hasPendingBackgroundWork =
    (thread.runningSubagentCount ?? 0) > 0 ||
    backgroundWorkHoldsCompletion(thread.pendingBackgroundTasks ?? []);
  const isRunning =
    !isBlockedOnWait &&
    (runtimeStatus === "preparing" ||
      runtimeStatus === "queued" ||
      runtimeStatus === "starting" ||
      runtimeStatus === "running" ||
      runtimeStatus === "waiting" ||
      latestRunStatus === "running" ||
      Boolean(thread.remoteWorking));
  const isWaiting = isBlockedOnWait || runtimeStatus === "idle" || hasPendingBackgroundWork;
  const isFailed = runtimeStatus === "failed" || latestRunStatus === "failed";
  const phase = needsApproval
    ? "waiting_for_approval"
    : needsInput
      ? "waiting_for_input"
      : isRunning
        ? "running"
        : isWaiting
          ? "waiting"
          : isFailed
            ? "failed"
            : "completed";
  const status = needsApproval
    ? "Approval"
    : needsInput
      ? "Input"
      : isRunning
        ? "Working"
        : isWaiting
          ? "Waiting"
          : isFailed
            ? "Failed"
            : "Done";
  const updatedAt = Date.parse(thread.updatedAt) || Date.now();
  return {
    path: `/threads/${String(thread.environmentId)}/${String(thread.id)}`,
    title,
    project,
    status,
    phase,
    detail: status,
    updatedAt,
    latestUserMessageAt: Date.parse(thread.latestUserMessageAt ?? "") || 0,
    latestRunId: thread.latestRun ? String(thread.latestRun.runId) : null,
  };
}

interface StepProgressSnapshot {
  readonly done: number;
  readonly total: number;
  readonly detail: string;
  readonly latestUserMessageAt: string | null;
}

interface PlanStepLike {
  readonly status?: string;
  readonly text?: string;
}

interface PlanLike {
  readonly kind?: string;
  readonly status?: string;
  readonly runId?: string | null;
  readonly steps?: ReadonlyArray<PlanStepLike>;
}

function extractTodoStepProgress(
  detailResult: unknown,
  latestUserMessageAt: string | null,
  latestRunId: string | null,
  isRunning: boolean,
): StepProgressSnapshot | null {
  if (!detailResult || typeof detailResult !== "object") return null;
  const unwrapped =
    "_tag" in detailResult
      ? AsyncResult.getOrElse(detailResult as AsyncResult.AsyncResult<unknown, unknown>, () => null)
      : detailResult;
  if (!unwrapped || typeof unwrapped !== "object") return null;
  const rawData = (unwrapped as { readonly data?: Option.Option<unknown> }).data;
  const projection = (rawData && Option.isOption(rawData) ? Option.getOrNull(rawData) : null) as {
    readonly plans?: ReadonlyArray<PlanLike>;
    readonly runs?: ReadonlyArray<{ readonly id?: string; readonly ordinal?: number }>;
  } | null;
  const plans = projection?.plans;
  if (!Array.isArray(plans) || plans.length === 0) return null;

  const runOrdinals = new Map<string, number>();
  for (const run of projection?.runs ?? []) {
    if (typeof run?.id === "string" && typeof run?.ordinal === "number") {
      runOrdinals.set(run.id, run.ordinal);
    }
  }

  let latest: PlanLike | null = null;
  let latestOrdinal = -1;
  for (const plan of plans) {
    if (plan?.kind !== "todo_list" || plan?.status === "superseded") continue;
    const steps = plan.steps;
    if (!Array.isArray(steps) || steps.length === 0) continue;
    // Ignore plans from older runs when we know the active run id.
    if (latestRunId && typeof plan.runId === "string" && plan.runId !== latestRunId) continue;
    const ordinal = typeof plan.runId === "string" ? (runOrdinals.get(plan.runId) ?? 0) : 0;
    if (latest === null || ordinal >= latestOrdinal) {
      latest = plan;
      latestOrdinal = ordinal;
    }
  }
  if (!latest?.steps || latest.steps.length === 0) return null;

  const total = latest.steps.length;
  const done = latest.steps.filter((s) => s?.status === "completed").length;
  // Once all steps are already completed and a new turn is running, drop back to a
  // normal notification instead of re-showing the finished progress bar.
  if (isRunning && done >= total) return null;

  const activeStep =
    latest.steps.find((s) => s?.status === "running") ??
    latest.steps.find((s) => s?.status === "pending");
  const activeText = typeof activeStep?.text === "string" ? activeStep.text.trim() : "";
  const detail = activeText
    ? `Step ${Math.min(done + 1, total)}/${total} · ${activeText}`
    : `All ${done}/${total} steps done`;
  return { done, total, detail, latestUserMessageAt };
}

export interface AndroidNotificationRuntimeHooks {
  readonly onThreadsUpdated?: (summaries: ReadonlyArray<AndroidNotificationThreadSummary>) => void;
  readonly onAction?: (
    event: AndroidAgentActionEvent,
    parsed: { readonly environmentId: EnvironmentId; readonly threadId: ThreadId },
  ) => boolean;
}

/** Matches the relay's key, so a push and the in-app alert share one notification. */
function alertGroup(path: string): string {
  return JSON.stringify(path.replace(/^\/threads\//, "").split("/"));
}

function settledAlert(
  thread: AndroidNotificationThreadSummary,
  pendingRequest: PendingNotificationRequest | null,
): Record<string, string> {
  const body =
    thread.phase === "waiting_for_approval"
      ? pendingRequest?.kind === "approval"
        ? pendingRequest.detail
        : `Approval needed · ${thread.project}`
      : thread.phase === "waiting_for_input"
        ? pendingRequest?.kind === "user_input"
          ? pendingRequest.detail
          : `Question for you · ${thread.project}`
        : thread.phase === "failed"
          ? `Failed · ${thread.project}`
          : `Finished · ${thread.project}`;
  return {
    alert_id: `local:${thread.path}:${thread.phase}:${Date.now()}`,
    alert_group: alertGroup(thread.path),
    alert_title: thread.title,
    alert_body: body,
    alert_path: thread.path,
  };
}

function requestFields(request: PendingNotificationRequest | null): Record<string, string> {
  if (request?.kind === "approval") return { request_id: request.requestId };
  if (request?.kind === "user_input") return { input_payload: request.inputPayloadJson };
  return {};
}

/** Alerts for one thread without touching the live progress card. */
function postThreadAlert(thread: AndroidNotificationThreadSummary): void {
  const parsed = parseThreadPath(thread.path);
  const pendingRequest = parsed
    ? extractPendingNotificationRequest(parsed.environmentId, parsed.threadId)
    : null;
  showAndroidShowcaseAgentActivity({
    alert_only: "true",
    activity_phase: thread.phase,
    activity_path: thread.path,
    activity_line_0: `${thread.status}\t${thread.title}\t${thread.project}`,
    updated_at: String(Date.now()),
    ...requestFields(pendingRequest),
    ...settledAlert(thread, pendingRequest),
  });
}

/**
 * Mirrors live T3 Connect thread progress and pending approval/input requests to
 * Android Live Update notifications and dispatches quick notification actions.
 */
export function installAndroidNotificationRuntime(
  navigate: (href: string) => void,
  hooks?: AndroidNotificationRuntimeHooks,
): () => void {
  if (Platform.OS !== "android") return () => {};

  const handledIds = new Set<string>();

  const handleAction = (event: AndroidAgentActionEvent): void => {
    if (handledIds.has(event.id)) return;
    handledIds.add(event.id);
    const parsed = parseThreadPath(event.threadPath);
    if (!parsed) return;
    if (hooks?.onAction?.(event, parsed)) return;
    dispatchQuickInputAction(event, parsed, navigate);
  };

  const drainPending = (): void => {
    for (const action of consumePendingAndroidAgentActions()) {
      handleAction(action);
    }
  };

  const previousPhaseByPath = new Map<string, string>();
  const retainedStepsByPath = new Map<string, StepProgressSnapshot>();
  const latestUserMessageByPath = new Map<string, string | null>();
  let lastSummaries: ReadonlyArray<AndroidNotificationThreadSummary> = [];
  let watchedHeroKey: string | null = null;
  let unsubscribeHeroDetail: (() => void) | null = null;
  let unsubscribeHeroRequests: (() => void) | null = null;
  let lastActivitySignature = "";
  let lastAlertedRequestId: string | null = null;
  // Clear any orphaned live notification left over from a prior app process on first empty sync.
  let activityShown = true;

  const refreshHeroSteps = (
    hero: AndroidNotificationThreadSummary,
    detailState: unknown,
  ): StepProgressSnapshot | null => {
    const userMsgAt = latestUserMessageByPath.get(hero.path) ?? null;
    const isRunning = hero.phase === "running" || hero.phase === "waiting";
    const live = extractTodoStepProgress(detailState, userMsgAt, hero.latestRunId, isRunning);
    if (live) {
      retainedStepsByPath.set(hero.path, live);
      return live;
    }
    const retained = retainedStepsByPath.get(hero.path) ?? null;
    if (
      retained &&
      (retained.latestUserMessageAt !== userMsgAt || (isRunning && retained.done >= retained.total))
    ) {
      retainedStepsByPath.delete(hero.path);
      return null;
    }
    return retained;
  };

  const ensureHeroDetailSubscription = (hero: AndroidNotificationThreadSummary): void => {
    if (watchedHeroKey === hero.path) return;
    unsubscribeHeroDetail?.();
    unsubscribeHeroDetail = null;
    unsubscribeHeroRequests?.();
    unsubscribeHeroRequests = null;
    watchedHeroKey = hero.path;
    const parsed = parseThreadPath(hero.path);
    if (!parsed) return;
    const detailAtom = environmentThreads.stateAtom(parsed.environmentId, parsed.threadId);
    unsubscribeHeroDetail = appAtomRegistry.subscribe(detailAtom, () => {
      try {
        if (lastSummaries.length > 0) {
          mirrorLocalNotification(lastSummaries);
        }
      } catch (error) {
        console.warn("[android-notifications] hero step sync failed", error);
      }
    });
    const requestsAtom = environmentThreadDetails.pendingRequestsAtom(parsed);
    unsubscribeHeroRequests = appAtomRegistry.subscribe(requestsAtom, () => {
      try {
        if (lastSummaries.length > 0) {
          mirrorLocalNotification(lastSummaries);
        }
      } catch (error) {
        console.warn("[android-notifications] hero pending request sync failed", error);
      }
    });
  };

  const mirrorLocalNotification = (
    summaries: ReadonlyArray<AndroidNotificationThreadSummary>,
  ): void => {
    const activeThreads = summaries.filter((t) => isActivePhase(t.phase));
    const newlySettled = findNewlySettled(previousPhaseByPath, summaries);
    for (const t of summaries) {
      previousPhaseByPath.set(t.path, t.phase);
      if (t.phase === "completed" || t.phase === "failed") {
        retainedStepsByPath.delete(t.path);
      }
    }
    const visibleRows = activeThreads.slice(0, 5);
    const settledHero = newlySettled.find((t) => t === visibleRows[0]);
    for (const t of newlySettled) {
      if (t !== settledHero) postThreadAlert(t);
    }
    if (visibleRows.length === 0) {
      lastActivitySignature = "";
      if (activityShown) {
        activityShown = false;
        showAndroidShowcaseAgentActivity({
          active: "false",
          activity_phase: "completed",
          activity_active_count: "0",
          updated_at: String(Date.now()),
        });
      }
      return;
    }

    const hero = visibleRows[0]!;
    ensureHeroDetailSubscription(hero);
    const parsedHero = parseThreadPath(hero.path);
    const rowSteps = visibleRows.map((row) => {
      const parsed = parseThreadPath(row.path);
      return parsed
        ? refreshHeroSteps(
            row,
            appAtomRegistry.get(
              environmentThreads.stateAtom(parsed.environmentId, parsed.threadId),
            ),
          )
        : null;
    });
    const heroSteps = rowSteps[0] ?? null;
    const pendingRequest = parsedHero
      ? extractPendingNotificationRequest(parsedHero.environmentId, parsedHero.threadId)
      : null;
    const isHeroAwaitingUser =
      hero.phase === "waiting_for_approval" || hero.phase === "waiting_for_input";
    const newInteractiveRequest =
      isHeroAwaitingUser &&
      pendingRequest !== null &&
      pendingRequest.requestId !== lastAlertedRequestId;

    const attentionCount = activeThreads.filter(
      (t) => t.phase === "waiting_for_approval" || t.phase === "waiting_for_input",
    ).length;
    const signature = [
      String(activeThreads.length),
      ...visibleRows.flatMap((row, index) => {
        const steps = rowSteps[index];
        return [
          row.path,
          row.phase,
          row.title,
          steps ? `${steps.done}/${steps.total}:${steps.detail}` : "",
        ];
      }),
      pendingRequest ? `${pendingRequest.kind}:${pendingRequest.requestId}` : "",
      settledHero ? "settled" : "",
    ].join("|");
    if (signature === lastActivitySignature) return;
    lastActivitySignature = signature;

    const payload: Record<string, string> = {
      active: "true",
      activity_phase: hero.phase,
      activity_active_count: String(activeThreads.length),
      activity_attention_count: String(attentionCount),
      activity_path: hero.path,
      updated_at: String(Date.now()),
    };
    if (heroSteps) {
      payload.activity_progress_done = String(heroSteps.done);
      payload.activity_progress_total = String(heroSteps.total);
      payload.activity_detail = heroSteps.detail;
    } else if (pendingRequest) {
      payload.activity_detail = pendingRequest.detail;
    }
    Object.assign(payload, requestFields(pendingRequest));
    visibleRows.forEach((row, index) => {
      payload[`activity_line_${index}`] = `${row.status}\t${row.title}\t${row.project}`;
    });
    if (visibleRows.length > 1) {
      payload.activity_threads = JSON.stringify(
        visibleRows.map((row, index) => {
          const steps = rowSteps[index];
          return {
            path: row.path,
            title: row.title,
            project: row.project,
            status: row.status,
            phase: row.phase,
            detail: steps?.detail ?? row.detail,
            progressDone: steps?.done ?? null,
            progressTotal: steps?.total ?? null,
          };
        }),
      );
    }
    if (newInteractiveRequest && pendingRequest) {
      lastAlertedRequestId = pendingRequest.requestId;
      payload.alert_id = `local:${hero.path}:${pendingRequest.kind}:${pendingRequest.requestId}`;
      payload.alert_group = alertGroup(hero.path);
      payload.alert_title = hero.title;
      payload.alert_body = pendingRequest.detail;
      payload.alert_path = hero.path;
    } else if (settledHero) {
      Object.assign(payload, settledAlert(settledHero, pendingRequest));
    }
    activityShown = true;
    showAndroidShowcaseAgentActivity(payload);
  };

  const pushThreads = (rawThreads: ReadonlyArray<EnvironmentThreadShell>): void => {
    try {
      for (const thread of rawThreads) {
        const path = `/threads/${String(thread.environmentId)}/${String(thread.id)}`;
        latestUserMessageByPath.set(path, thread.latestUserMessageAt ?? null);
      }
      const summaries = rawThreads
        .map((thread) => summarizeThread(thread))
        .sort(compareAndroidThreads)
        .slice(0, 12);
      lastSummaries = summaries;
      hooks?.onThreadsUpdated?.(summaries);
      mirrorLocalNotification(summaries);
    } catch (error) {
      console.warn("[android-notifications] thread sync failed", error);
    }
  };

  const unsubscribeThreads = appAtomRegistry.subscribe(
    environmentThreadShells.liveNavigationThreadShellsAtom,
    (threads) => {
      if (Array.isArray(threads)) {
        pushThreads(threads);
      }
    },
  );
  const unsubscribeActions = subscribeAndroidAgentActions(handleAction);
  let promptedLiveUpdates = false;
  const maybePromptLiveUpdates = async (): Promise<void> => {
    if (promptedLiveUpdates) return;
    if (!supportsAndroidLiveUpdateSettings() || canPostAndroidLiveUpdates()) return;
    promptedLiveUpdates = true;
    const m = await getMessages();
    Alert.alert(
      m(msg("Enable Live Notifications")),
      m(msg("Allow T3 Code to show active session counts in your status bar and Now Bar.")),
      [
        { text: m(msg("Not now")), style: "cancel" },
        {
          text: m(msg("Open Settings")),
          onPress: () => {
            void openAndroidLiveUpdateSettings();
          },
        },
      ],
    );
  };

  const promptTimer = setTimeout(() => {
    void maybePromptLiveUpdates();
  }, 1200);

  const appStateSub = AppState.addEventListener("change", (state) => {
    if (state === "active") {
      drainPending();
      const rearmed = rearmAndroidAgentActivity();
      if (
        lastSummaries.length > 0 &&
        (rearmed || (supportsAndroidLiveUpdateSettings() && canPostAndroidLiveUpdates()))
      ) {
        lastActivitySignature = "";
        mirrorLocalNotification(lastSummaries);
      }
    }
  });
  queueMicrotask(() => {
    if (AppState.currentState === "active") rearmAndroidAgentActivity();
    drainPending();
    try {
      const initial = appAtomRegistry.get(environmentThreadShells.liveNavigationThreadShellsAtom);
      if (Array.isArray(initial) && initial.length > 0) {
        pushThreads(initial);
      }
    } catch (error) {
      console.warn("[android-notifications] initial sync failed", error);
    }
  });

  return () => {
    clearTimeout(promptTimer);
    unsubscribeThreads();
    unsubscribeHeroDetail?.();
    unsubscribeHeroRequests?.();
    unsubscribeActions();
    appStateSub.remove();
  };
}
