import { invoke } from "@tauri-apps/api/core";
import { listen, type UnlistenFn } from "@tauri-apps/api/event";
import type {
  AppSnapshot,
  DesktopSettings,
  LogEntry,
  VpnSnapshot,
} from "./types";

const isTauriEnv = () =>
  typeof window !== "undefined" && "__TAURI_INTERNALS__" in window;

const fallbackSnapshot: AppSnapshot = {
  subscriptions: [],
  servers: [],
  selectedServerId: null,
  chainExitServerId: null,
  settings: {
    showTechnicalDetails: false,
    autoSelect: true,
    proxyPort: 10808,
    routingPreset: "ALL_VPN",
    systemProxyEnabled: true,
    pingUrl: "https://www.gstatic.com/generate_204",
    pingTimeoutMs: 4500,
  },
  vpn: {
    state: "disconnected",
    connectedSinceMs: null,
    activeServerId: null,
    activeSocksPort: null,
    activeHttpPort: null,
    systemProxyApplied: false,
    coreVersion: null,
    lastError: null,
  },
  logs: [
    {
      id: 1,
      ts: Date.now(),
      level: "info",
      source: "ui",
      message: "Предпросмотр в браузере — для реального ядра запустите Tauri Desktop",
    },
  ],
  appVersion: "0.1.0",
  platform: "web",
};

export const api = {
  getSnapshot: () =>
    isTauriEnv()
      ? invoke<AppSnapshot>("get_snapshot")
      : Promise.resolve(fallbackSnapshot),
  importSubscriptionUrl: (url: string, customName?: string) =>
    invoke<AppSnapshot>("import_subscription_url", { url, customName }),
  refreshSubscription: (subscriptionId: string) =>
    invoke<AppSnapshot>("refresh_subscription", { subscriptionId }),
  importRawText: (rawText: string, sourceLabel?: string) =>
    invoke<AppSnapshot>("import_raw_text", { rawText, sourceLabel }),
  selectServer: (serverId: string) =>
    invoke<AppSnapshot>("select_server", { serverId }),
  setChainServer: (serverId: string | null) =>
    invoke<AppSnapshot>("set_chain_server", { serverId }),
  toggleFavorite: (serverId: string) =>
    invoke<AppSnapshot>("toggle_favorite", { serverId }),
  updateServerName: (serverId: string, name: string) =>
    invoke<AppSnapshot>("update_server_name", { serverId, name }),
  deleteServer: (serverId: string) =>
    invoke<AppSnapshot>("delete_server", { serverId }),
  deleteSubscription: (subscriptionId: string) =>
    invoke<AppSnapshot>("delete_subscription", { subscriptionId }),
  connectVpn: () => invoke<VpnSnapshot>("connect_vpn"),
  disconnectVpn: () => invoke<VpnSnapshot>("disconnect_vpn"),
  togglePause: () => invoke<VpnSnapshot>("toggle_pause"),
  pingServer: (serverId: string) =>
    invoke<AppSnapshot>("ping_server", { serverId }),
  pingServers: (subscriptionId?: string) =>
    invoke<AppSnapshot>("ping_servers", { subscriptionId }),
  getLogs: () => invoke<LogEntry[]>("get_logs"),
  clearLogs: () => invoke<void>("clear_logs"),
  exportLogsText: () => invoke<string>("export_logs_text"),
  updateSettings: (settings: DesktopSettings) =>
    invoke<AppSnapshot>("update_settings", { settings }),
  onLog: async (cb: (entry: LogEntry) => void): Promise<UnlistenFn> => {
    if (!isTauriEnv()) return () => {};
    return listen<LogEntry>("vela://log", (ev) => cb(ev.payload));
  },
  onStatus: async (cb: (snap: VpnSnapshot) => void): Promise<UnlistenFn> => {
    if (!isTauriEnv()) return () => {};
    return listen<VpnSnapshot>("vela://status", (ev) => cb(ev.payload));
  },
};

export function formatDuration(ms: number): string {
  const totalSec = Math.max(0, Math.floor(ms / 1000));
  const h = Math.floor(totalSec / 3600);
  const m = Math.floor((totalSec % 3600) / 60);
  const s = totalSec % 60;
  return [h, m, s].map((v) => String(v).padStart(2, "0")).join(":");
}

export function formatBytes(bytes: number): string {
  if (bytes <= 0) return "0 Б";
  const units = ["Б", "КБ", "МБ", "ГБ", "ТБ"];
  let val = bytes;
  let i = 0;
  while (val >= 1024 && i < units.length - 1) {
    val /= 1024;
    i += 1;
  }
  return `${val.toFixed(i >= 3 ? 1 : 0)} ${units[i]}`;
}

export function formatLogTime(ts: number): string {
  const d = new Date(ts);
  return [d.getHours(), d.getMinutes(), d.getSeconds()]
    .map((n) => String(n).padStart(2, "0"))
    .join(":");
}

export function latencyColorClass(ms: number | null): string {
  if (ms === null || ms <= 0) return "text-textSecondary";
  if (ms <= 120) return "text-accentEmerald";
  if (ms <= 300) return "text-warningAmber";
  return "text-dangerCoral";
}
