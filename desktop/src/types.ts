export type VpnState =
  | "disconnected"
  | "connecting"
  | "connected"
  | "paused"
  | "error";

export type NetworkMode = "system_proxy" | "tun";
export type SplitTunnelMode = "all_except" | "only_selected";

export interface TrafficStats {
  rxBytes: number;
  txBytes: number;
  rxBps: number;
  txBps: number;
  historyRxBps: number[];
}

export interface ServiceStatus {
  installed: boolean;
  running: boolean;
  ipcReachable: boolean;
  wintunPresent: boolean;
  version: string | null;
  message: string;
}

export interface AwgEditParams {
  endpoint: string;
  mtu: number | null;
  keepalive: number | null;
  dns: string;
  jc: number | null;
  jmin: number | null;
  jmax: number | null;
  s1: number | null;
  s2: number | null;
  h1: number | null;
  h2: number | null;
  h3: number | null;
  h4: number | null;
  hasPrivateKey: boolean;
  hasPresharedKey: boolean;
  privateKey?: string | null;
  presharedKey?: string | null;
}

export interface DesktopSubscriptionView {
  id: string;
  name: string;
  hasUrl: boolean;
  uploadBytes: number;
  downloadBytes: number;
  totalBytes: number;
  expireEpochSec: number;
  updatedAtMs: number;
  serverCount: number;
}

export interface DesktopServerView {
  id: string;
  subscriptionId: string | null;
  name: string;
  protocol: string;
  displayProtocol: string;
  host: string;
  port: number;
  flagEmoji: string;
  countryCode: string;
  isFavorite: boolean;
  isAwg: boolean;
  isChainCapable: boolean;
  network: string;
  tlsEnabled: boolean;
  sni: string | null;
  latencyMs: number | null;
  lastPingAtMs: number | null;
}

export interface DesktopSettings {
  showTechnicalDetails: boolean;
  autoSelect: boolean;
  proxyPort: number;
  routingPreset: string;
  systemProxyEnabled: boolean;
  pingUrl: string;
  pingTimeoutMs: number;
  networkMode: NetworkMode;
  splitTunnelEnabled: boolean;
  splitTunnelMode: SplitTunnelMode;
  splitTunnelApps: string[];
  killSwitchEnabled: boolean;
  dnsPreset: string;
}

export interface LogEntry {
  id: number;
  ts: number;
  level: string;
  source: string;
  message: string;
}

export interface VpnSnapshot {
  state: VpnState;
  connectedSinceMs: number | null;
  activeServerId: string | null;
  activeModeLabel: string | null;
  activeNetworkMode: NetworkMode | null;
  activeSocksPort: number | null;
  activeHttpPort: number | null;
  systemProxyApplied: boolean;
  killSwitchApplied: boolean;
  usingServiceIpc: boolean;
  coreVersion: string | null;
  lastError: string | null;
}

export interface AppSnapshot {
  subscriptions: DesktopSubscriptionView[];
  servers: DesktopServerView[];
  selectedServerId: string | null;
  chainExitServerId: string | null;
  settings: DesktopSettings;
  vpn: VpnSnapshot;
  stats: TrafficStats;
  logs: LogEntry[];
  appVersion: string;
  platform: string;
}

export type NavTab = "home" | "servers" | "logs" | "settings";
