import { describe, expect, it } from "vite-plus/test";

import {
  compareAndroidThreads,
  findNewlySettled,
  type AndroidThreadState,
} from "./androidThreadOrder";

function thread(
  path: string,
  phase: string,
  latestUserMessageAt: number,
  updatedAt: number,
): AndroidThreadState {
  return { path, phase, latestUserMessageAt, updatedAt };
}

function order(...threads: ReadonlyArray<AndroidThreadState>): ReadonlyArray<string> {
  return threads.toSorted(compareAndroidThreads).map((item) => item.path);
}

describe("android thread notifications", () => {
  it("reports every thread that settles in the same sync", () => {
    const previous = new Map([
      ["a", "running"],
      ["b", "running"],
      ["c", "running"],
      ["done", "completed"],
    ]);
    const settled = findNewlySettled(previous, [
      thread("a", "completed", 1, 4),
      thread("b", "failed", 2, 4),
      thread("c", "running", 3, 4),
      thread("done", "completed", 0, 1),
      thread("unseen", "completed", 0, 1),
    ]);
    expect(settled.map((item) => item.path)).toEqual(["a", "b"]);
  });

  it("keeps running threads in place while their activity updates", () => {
    expect(order(thread("a", "running", 1, 3), thread("b", "running", 2, 4))).toEqual(["b", "a"]);
    expect(order(thread("a", "running", 1, 9), thread("b", "running", 2, 4))).toEqual(["b", "a"]);
  });

  it("puts waiting threads first and the latest finish ahead of older ones", () => {
    expect(
      order(
        thread("old", "completed", 9, 1),
        thread("new", "failed", 1, 8),
        thread("run", "running", 5, 5),
        thread("ask", "waiting_for_input", 1, 1),
      ),
    ).toEqual(["ask", "run", "new", "old"]);
  });

  it("silently updates to waiting without firing a finished alert", () => {
    const previous = new Map([
      ["bg", "running"],
      ["done", "waiting"],
    ]);
    const settled = findNewlySettled(previous, [
      thread("bg", "waiting", 2, 5),
      thread("done", "completed", 1, 6),
    ]);
    expect(settled.map((item) => item.path)).toEqual(["done"]);
    expect(
      order(
        thread("done", "completed", 9, 1),
        thread("bg", "waiting", 2, 5),
        thread("run", "running", 3, 4),
      ),
    ).toEqual(["run", "bg", "done"]);
  });
});
