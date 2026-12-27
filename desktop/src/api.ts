import { invoke } from "@tauri-apps/api/core";
import { listen, type UnlistenFn } from "@tauri-apps/api/event";
import type {
  AppSnapshot,
  AwgEditParams,
  BackupImportSummary,
  DesktopSettings,
  DesktopUpdateInfo,
  DiagnosticsSnapshot,
  LogEntry,
  RoutingProfile,
  ServiceStatus,
  TrafficStats,
  VpnSnapshot,
} from "./types";

const isTauriEnv = () =>
  typeof window !== "undefined" && "__TAURI_INTERNALS__" in window;

const fallbackSnapshot: AppSnapshot = {
  subscriptions: [],
  servers: [],
  selectedServerId: null,
  chainExitServerId: null,
  routingProfiles: [],
  activeRoutingProfileId: null,
  settings: {
    showTechnicalDetails: false,
    autoSelect: true,
    proxyPort: 10808,
    routingPreset: "ALL_VPN",
    systemProxyEnabled: true,
    pingUrl: "https://www.gstatic.com/generate_204",
    pingTimeoutMs: 4500,
    networkMode: "system_proxy",
    splitTunnelEnabled: false,
    splitTunnelMode: "all_except",
    splitTunnelApps: [],
    killSwitchEnabled: false,
    dnsPreset: "CLOUDFLARE",
  },
  vpn: {
    state: "disconnected",
    connectedSinceMs: null,
    activeServerId: null,
    activeModeLabel: null,
    activeNetworkMode: null,
    activeSocksPort: null,
    activeHttpPort: null,
    systemProxyApplied: false,
    killSwitchApplied: false,
    usingServiceIpc: false,
    coreVersion: null,
    lastError: null,
  },
  stats: {
    rxBytes: 0,
    txBytes: 0,
    rxBps: 0,
    txBps: 0,
    historyRxBps: [],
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

const fallbackServiceStatus: ServiceStatus = {
  installed: false,
  running: false,
  ipcReachable: false,
  wintunPresent: false,
  version: null,
  message: "Предпросмотр в браузере",
};

export const api = {
  getSnapshot: () =>
    isTauriEnv()
      ? invoke<AppSnapshot>("get_snapshot")
      : Promise.resolve(fallbackSnapshot),
  getServiceStatus: () =>
    isTauriEnv()
      ? invoke<ServiceStatus>("get_service_status")
      : Promise.resolve(fallbackServiceStatus),
  installTunService: () => invoke<ServiceStatus>("install_tun_service"),
  uninstallTunService: () => invoke<ServiceStatus>("uninstall_tun_service"),
  listRunningProcesses: () =>
    isTauriEnv()
      ? invoke<string[]>("list_running_processes")
      : Promise.resolve(["chrome.exe", "discord.exe", "steam.exe"]),
  resetNetworkEmergency: () =>
    invoke<VpnSnapshot>("reset_network_emergency"),
  getServerAwgParams: (serverId: string) =>
    invoke<AwgEditParams>("get_server_awg_params", { serverId }),
  revealServerAwgKeys: (serverId: string) =>
    invoke<[string, string | null]>("reveal_server_awg_keys", { serverId }),
  updateServerAwgParams: (serverId: string, params: AwgEditParams) =>
    invoke<AppSnapshot>("update_server_awg_params", { serverId, params }),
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
  setActiveRoutingProfile: (profileId: string, templateKind?: string) =>
    invoke<AppSnapshot>("set_active_routing_profile", {
      profileId,
      templateKind,
    }),
  exportRoutingProfileUri: (profileId: string) =>
    invoke<string>("export_routing_profile_uri", { profileId }),
  previewRoutingProfile: (rawInput: string) =>
    invoke<RoutingProfile>("preview_routing_profile", { rawInput }),
  importRoutingProfile: (rawInput: string) =>
    invoke<AppSnapshot>("import_routing_profile", { rawInput }),
  exportBackupJson: (includeSubscriptionUrls: boolean, password?: string) =>
    invoke<string>("export_backup_json", {
      includeSubscriptionUrls,
      password,
    }),
  importBackupJson: (rawJson: string, password?: string) =>
    invoke<[AppSnapshot, BackupImportSummary]>("import_backup_json", {
      rawJson,
      password,
    }),
  isBackupEncrypted: (rawJson: string) =>
    invoke<boolean>("is_backup_encrypted", { rawJson }),
  runNetworkDiagnostics: () =>
    invoke<DiagnosticsSnapshot>("run_network_diagnostics"),
  checkDesktopUpdate: () => invoke<DesktopUpdateInfo>("check_desktop_update"),
  onLog: async (cb: (entry: LogEntry) => void): Promise<UnlistenFn> => {
    if (!isTauriEnv()) return () => {};
    return listen<LogEntry>("vela://log", (ev) => cb(ev.payload));
  },
  onStatus: async (cb: (snap: VpnSnapshot) => void): Promise<UnlistenFn> => {
    if (!isTauriEnv()) return () => {};
    return listen<VpnSnapshot>("vela://status", (ev) => cb(ev.payload));
  },
  onStats: async (cb: (stats: TrafficStats) => void): Promise<UnlistenFn> => {
    if (!isTauriEnv()) return () => {};
    return listen<TrafficStats>("vela://stats", (ev) => cb(ev.payload));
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

export function formatSpeed(bps: number): string {
  if (bps < 1024) return `${bps} Б/с`;
  if (bps < 1024 * 1024) return `${(bps / 1024).toFixed(0)} КБ/с`;
  return `${(bps / (1024 * 1024)).toFixed(1)} МБ/с`;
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
