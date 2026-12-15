import Constants from "expo-constants";
import { requireOptionalNativeModule } from "expo";
import { Linking, Platform } from "react-native";

export interface AndroidAutoThreadSummary {
  path: string;
  title: string;
  project: string;
  status: string;
  phase: string;
  detail: string;
  updatedAt: number;
}

export interface AndroidAutoActionEvent {
  id: string;
  kind: "reply" | "approve" | "deny" | string;
  threadPath: string;
  text: string | null;
  createdAt: number;
}

interface AndroidAgentNotifications {
  configure(deviceId: string, userId: string, scheme: string, ongoingEnabled: boolean): void;
  clear(): void;
  setThreadOnScreen?(path: string | null): void;
  openLiveUpdateSettings?(): boolean;
  showShowcaseActivity?(scheme: string, data: Record<string, string>): void;
  syncAutoThreads?(threadsJson: string): void;
  consumePendingAutoActions?(): Array<AndroidAutoActionEvent>;
  addListener?(
    eventName: "onAutoAction",
    listener: (event: AndroidAutoActionEvent) => void,
  ): { remove(): void };
}

const native =
  Platform.OS === "android"
    ? requireOptionalNativeModule<AndroidAgentNotifications>("T3AgentNotifications")
    : null;

export function supportsAndroidAgentNotifications(): boolean {
  return typeof native?.configure === "function" && typeof native?.clear === "function";
}

function appScheme(): string {
  const scheme = Constants.expoConfig?.scheme;
  return (Array.isArray(scheme) ? scheme[0] : scheme) ?? "t3code";
}

export function configureAndroidAgentNotifications(
  deviceId: string,
  userId: string,
  ongoingEnabled: boolean,
): void {
  native?.configure?.(deviceId, userId, appScheme(), ongoingEnabled);
}

export function showAndroidShowcaseAgentActivity(data: Record<string, string>): boolean {
  if (!native?.showShowcaseActivity) return false;
  native.showShowcaseActivity(appScheme(), data);
  return true;
}

export function clearAndroidAgentNotifications(): void {
  native?.clear?.();
}

export function setAndroidThreadOnScreen(path: string | null): void {
  native?.setThreadOnScreen?.(path);
}

export function supportsAndroidLiveUpdateSettings(): boolean {
  return Platform.OS === "android" && Number(Platform.Version) >= 36;
}

export async function openAndroidLiveUpdateSettings(): Promise<void> {
  if (!native?.openLiveUpdateSettings?.()) {
    await Linking.openSettings();
  }
}

export function syncAndroidAutoThreads(threads: ReadonlyArray<AndroidAutoThreadSummary>): void {
  native?.syncAutoThreads?.(JSON.stringify(threads));
}

export function consumePendingAndroidAutoActions(): Array<AndroidAutoActionEvent> {
  return native?.consumePendingAutoActions?.() ?? [];
}

export function subscribeAndroidAutoActions(
  listener: (event: AndroidAutoActionEvent) => void,
): () => void {
  const subscription = native?.addListener?.("onAutoAction", listener);
  return () => subscription?.remove();
}
