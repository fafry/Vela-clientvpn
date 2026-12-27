export type VpnState =
  | "disconnected"
  | "connecting"
  | "connected"
  | "paused"
  | "error";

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
  activeSocksPort: number | null;
  activeHttpPort: number | null;
  systemProxyApplied: boolean;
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
  logs: LogEntry[];
  appVersion: string;
  platform: string;
}

export type NavTab = "home" | "servers" | "logs" | "settings";
