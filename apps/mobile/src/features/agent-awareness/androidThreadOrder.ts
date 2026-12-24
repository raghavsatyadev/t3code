export interface AndroidThreadState {
  readonly path: string;
  readonly phase: string;
  readonly updatedAt: number;
  readonly latestUserMessageAt: number;
}

function needsUser(phase: string): boolean {
  return phase === "waiting_for_approval" || phase === "waiting_for_input";
}

export function isActivePhase(phase: string): boolean {
  return phase === "running" || phase === "waiting" || needsUser(phase);
}

function phasePriority(phase: string): number {
  return needsUser(phase) ? 0 : phase === "running" ? 1 : phase === "waiting" ? 2 : 3;
}

/** A running thread's updatedAt moves with every step, which would make live cards swap places. */
export function compareAndroidThreads(a: AndroidThreadState, b: AndroidThreadState): number {
  const byPhase = phasePriority(a.phase) - phasePriority(b.phase);
  if (byPhase !== 0) return byPhase;
  const byTime = isActivePhase(a.phase)
    ? b.latestUserMessageAt - a.latestUserMessageAt
    : b.updatedAt - a.updatedAt;
  return byTime || a.path.localeCompare(b.path);
}

/** Every known thread that just finished, failed, or started waiting for the user. */
export function findNewlySettled<T extends AndroidThreadState>(
  previousPhaseByPath: ReadonlyMap<string, string>,
  threads: ReadonlyArray<T>,
): ReadonlyArray<T> {
  return threads.filter((thread) => {
    const previous = previousPhaseByPath.get(thread.path);
    return (
      previous !== undefined &&
      previous !== thread.phase &&
      thread.phase !== "running" &&
      thread.phase !== "waiting"
    );
  });
}
