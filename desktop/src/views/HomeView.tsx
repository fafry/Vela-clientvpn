import React, { useEffect, useMemo, useState } from "react";
import {
  Power,
  Pause,
  Play,
  RefreshCw,
  Activity,
  Plus,
  Clipboard,
  FileUp,
  ChevronRight,
} from "lucide-react";
import type { AppSnapshot, DesktopServerView } from "../types";
import {
  formatBytes,
  formatDuration,
  formatSpeed,
  latencyColorClass,
} from "../api";
import { FlagBadge } from "../components/FlagBadge";
import type { ImportMode } from "../components/ImportModal";

interface HomeViewProps {
  snapshot: AppSnapshot;
  busy: boolean;
  pinging: boolean;
  refreshing: boolean;
  onToggleConnect: () => void;
  onTogglePause: () => void;
  onOpenServers: () => void;
  onOpenImport: (mode: ImportMode) => void;
  onRefreshSub: (subId: string) => void;
  onPingAll: (subId?: string) => void;
}

const LiveSparkline: React.FC<{
  points: number[];
  active: boolean;
  paused: boolean;
}> = ({ points, active, paused }) => {
  const width = 220;
  const height = 34;
  const pad = 3;

  const d = useMemo(() => {
    if (!active || points.length < 2) {
      return `M${pad} ${height - 6} L${width - pad} ${height - 6}`;
    }
    const maxVal = Math.max(...points, 1024);
    const step = (width - pad * 2) / Math.max(points.length - 1, 1);
    return points
      .map((val, i) => {
        const x = pad + i * step;
        const norm = Math.min(1, val / maxVal);
        const y = height - pad - norm * (height - pad * 2);
        return `${i === 0 ? "M" : "L"}${x.toFixed(1)} ${y.toFixed(1)}`;
      })
      .join(" ");
  }, [points, active]);

  const stroke = paused ? "#E5A93B" : active ? "#2EE676" : "#262C28";
  return (
    <svg width={width} height={height} viewBox={`0 0 ${width} ${height}`}>
      <path
        d={d}
        fill="none"
        stroke={stroke}
        strokeWidth="2"
        strokeLinecap="round"
        strokeLinejoin="round"
      />
    </svg>
  );
};

export const HomeView: React.FC<HomeViewProps> = ({
  snapshot,
  busy,
  pinging,
  refreshing,
  onToggleConnect,
  onTogglePause,
  onOpenServers,
  onOpenImport,
  onRefreshSub,
  onPingAll,
}) => {
  const { vpn, stats, servers, subscriptions, selectedServerId, settings } =
    snapshot;
  const isConnected = vpn.state === "connected";
  const isPaused = vpn.state === "paused";
  const isConnecting = vpn.state === "connecting";
  const isError = vpn.state === "error";

  const [now, setNow] = useState(Date.now());
  useEffect(() => {
    if (!vpn.connectedSinceMs || (!isConnected && !isPaused)) return;
    setNow(Date.now());
    const id = window.setInterval(() => setNow(Date.now()), 1000);
    return () => window.clearInterval(id);
  }, [vpn.connectedSinceMs, isConnected, isPaused]);

  const selectedServer: DesktopServerView | undefined = useMemo(
    () => servers.find((s) => s.id === selectedServerId) ?? servers[0],
    [servers, selectedServerId],
  );

  const activeSub = useMemo(() => {
    if (!selectedServer?.subscriptionId) return subscriptions[0];
    return (
      subscriptions.find((s) => s.id === selectedServer.subscriptionId) ??
      subscriptions[0]
    );
  }, [subscriptions, selectedServer]);

  const plannedModeLabel = useMemo(() => {
    if (settings.networkMode === "tun") {
      return selectedServer?.protocol === "wireguard"
        ? "TUN · AmneziaWG (Direct L3)"
        : "TUN · Xray";
    }
    return "Системный прокси";
  }, [settings.networkMode, selectedServer]);

  const modeLabel = vpn.activeModeLabel ?? plannedModeLabel;

  const statusText = isConnected
    ? `Защищено · ${modeLabel}`
    : isPaused
    ? "На паузе · Прокси временно выкл."
    : isConnecting
    ? "Подключение..."
    : isError
    ? "Ошибка подключения"
    : "Отключено";

  const ringColor = isConnected
    ? "border-accentEmerald shadow-[0_0_52px_rgba(46,230,118,0.28)]"
    : isPaused
    ? "border-warningAmber shadow-[0_0_40px_rgba(229,169,59,0.22)]"
    : isError
    ? "border-dangerCoral/80"
    : "border-[#222B25] hover:border-accentEmeraldRing/70";

  const outerRingColor = isConnected
    ? "border-accentEmeraldRing/70 bg-accentEmeraldContainer/35"
    : isPaused
    ? "border-warningAmber/40 bg-warningAmber/5"
    : "border-[#171D1A] bg-[#111714]/60";

  const elapsed =
    vpn.connectedSinceMs && (isConnected || isPaused)
      ? formatDuration(now - vpn.connectedSinceMs)
      : "00:00:00";

  return (
    <div className="max-w-3xl mx-auto px-6 pt-5 pb-28 flex flex-col gap-5">
      {/* Header */}
      <div className="flex items-center justify-between">
        <div className="flex items-center gap-3">
          <div className="w-8 h-8 rounded-xl bg-accentEmeraldContainer border border-accentEmeraldRing/70 flex items-center justify-center">
            <span className="text-accentEmerald font-bold text-sm">V</span>
          </div>
          <div>
            <h1 className="text-xl font-bold tracking-[0.14em] text-textPrimary leading-none">
              VELA
            </h1>
            <p className="text-[11px] text-textSecondary mt-1">{modeLabel}</p>
          </div>
        </div>
        <div className="flex items-center gap-2 rounded-full bg-surfaceCard border border-borderSubtle px-3 py-1.5 text-xs text-textSecondary tabular-nums">
          <span
            className={`w-2 h-2 rounded-full ${
              isConnected
                ? "bg-accentEmerald shadow-[0_0_8px_#2EE676]"
                : isPaused
                ? "bg-warningAmber"
                : isError
                ? "bg-dangerCoral"
                : "bg-[#56625B]"
            }`}
          />
          <span>
            {settings.networkMode === "tun"
              ? vpn.killSwitchApplied
                ? "TUN · KS"
                : "TUN"
              : isConnected && vpn.activeHttpPort
              ? `127.0.0.1:${vpn.activeHttpPort}`
              : `HTTP :${settings.proxyPort + 1}`}
          </span>
        </div>
      </div>

      {/* Center Power Button + Timer + Live Telemetry */}
      <div className="flex flex-col items-center justify-center py-3 gap-3">
        <button
          type="button"
          onClick={onToggleConnect}
          disabled={busy || isConnecting}
          aria-label={isConnected ? "Отключить VPN" : "Подключить VPN"}
          className={`relative w-40 h-40 rounded-full border flex items-center justify-center transition-all duration-200 active:scale-[0.97] disabled:opacity-60 ${outerRingColor}`}
        >
          <div
            className={`w-32 h-32 rounded-full border-2 flex items-center justify-center bg-surfaceCard transition-all duration-200 ${ringColor}`}
          >
            <Power
              className={`w-11 h-11 transition-colors ${
                isConnected
                  ? "text-accentEmerald"
                  : isPaused
                  ? "text-warningAmber"
                  : isError
                  ? "text-dangerCoral"
                  : "text-textPrimary"
              }`}
            />
          </div>
        </button>

        <div className="text-center">
          <p
            className={`text-sm font-medium ${
              isConnected
                ? "text-accentEmerald"
                : isPaused
                ? "text-warningAmber"
                : isError
                ? "text-dangerCoral"
                : "text-textSecondary"
            }`}
          >
            {statusText}
          </p>
          <div className="text-4xl font-bold tracking-wider tabular-nums text-textPrimary mt-1">
            {elapsed}
          </div>
          <p className="text-[11px] text-textSecondary tabular-nums mt-1">
            ↓ {formatSpeed(stats.rxBps)} &nbsp; ↑ {formatSpeed(stats.txBps)}{" "}
            &nbsp;· за сессию {formatBytes(stats.rxBytes + stats.txBytes)}
          </p>
        </div>

        <LiveSparkline
          points={stats.historyRxBps}
          active={isConnected}
          paused={isPaused}
        />

        {vpn.lastError && (
          <div className="max-w-lg rounded-xl bg-dangerCoral/10 border border-dangerCoral/30 px-3.5 py-2 text-xs text-dangerCoral text-center">
            {vpn.lastError}
          </div>
        )}
      </div>

      {/* Selected Server Card */}
      <div className="rounded-2xl bg-surfaceCard border border-borderSubtle p-4 flex items-center justify-between gap-3">
        <button
          type="button"
          onClick={onOpenServers}
          className="flex items-center gap-3.5 min-w-0 flex-1 text-left group"
        >
          {selectedServer ? (
            <FlagBadge
              flagEmoji={selectedServer.flagEmoji}
              countryCode={selectedServer.countryCode}
            />
          ) : (
            <div className="w-10 h-10 rounded-[12px] bg-surfaceElevated border border-borderSubtle flex items-center justify-center text-textSecondary">
              🌐
            </div>
          )}
          <div className="min-w-0 flex-1">
            <div className="flex items-center gap-2">
              <span className="text-sm font-semibold text-textPrimary truncate">
                {selectedServer ? selectedServer.name : "Сервер не выбран"}
              </span>
              {selectedServer && (
                <span className="rounded-full bg-surfaceElevated border border-borderSubtle px-2 py-0.5 text-[10px] font-medium text-textSecondary">
                  {selectedServer.displayProtocol}
                </span>
              )}
            </div>
            <div className="flex items-center gap-2 text-xs text-textSecondary mt-0.5">
              {selectedServer ? (
                <>
                  <span
                    className={`tabular-nums font-medium ${latencyColorClass(
                      selectedServer.latencyMs,
                    )}`}
                  >
                    {selectedServer.latencyMs
                      ? `${selectedServer.latencyMs} мс`
                      : "—"}
                  </span>
                  {settings.showTechnicalDetails && (
                    <span className="truncate font-mono text-[11px]">
                      · {selectedServer.host}:{selectedServer.port}
                    </span>
                  )}
                </>
              ) : (
                <span>Нажмите, чтобы выбрать или добавить узел</span>
              )}
            </div>
          </div>
          <ChevronRight className="w-4 h-4 text-textSecondary group-hover:text-textPrimary shrink-0" />
        </button>

        {(isConnected || isPaused) &&
          vpn.activeNetworkMode !== "tun" && (
            <button
              type="button"
              onClick={onTogglePause}
              className="shrink-0 flex items-center gap-1.5 rounded-full bg-surfaceElevated border border-borderSubtle hover:border-accentEmeraldRing/60 px-3.5 py-2 text-xs font-medium text-textPrimary transition"
            >
              {isPaused ? (
                <>
                  <Play className="w-3.5 h-3.5 text-accentEmerald" />
                  <span>Возобновить</span>
                </>
              ) : (
                <>
                  <Pause className="w-3.5 h-3.5 text-warningAmber" />
                  <span>Пауза</span>
                </>
              )}
            </button>
          )}
      </div>

      {/* Active Subscription Card */}
      <div className="rounded-2xl bg-surfaceCard border border-borderSubtle p-4 flex items-center justify-between gap-3">
        <div className="min-w-0">
          <p className="text-[11px] uppercase tracking-wider text-textSecondary">
            Активная подписка
          </p>
          <p className="text-sm font-semibold text-textPrimary truncate mt-0.5">
            {activeSub ? activeSub.name : "Нет подписок"}
          </p>
          <p className="text-xs text-textSecondary mt-0.5 tabular-nums">
            {activeSub
              ? `${activeSub.serverCount} серв.${
                  activeSub.totalBytes > 0
                    ? ` · ${formatBytes(
                        activeSub.uploadBytes + activeSub.downloadBytes,
                      )} / ${formatBytes(activeSub.totalBytes)}`
                    : ""
                }`
              : `Всего серверов: ${servers.length}`}
          </p>
        </div>
        <div className="flex items-center gap-2 shrink-0">
          <button
            type="button"
            disabled={!activeSub?.hasUrl || refreshing}
            onClick={() => activeSub && onRefreshSub(activeSub.id)}
            title="Обновить подписку"
            className="w-10 h-10 rounded-full bg-surfaceElevated border border-borderSubtle hover:border-accentEmeraldRing/60 flex items-center justify-center text-textPrimary disabled:opacity-40 transition"
          >
            <RefreshCw
              className={`w-4 h-4 ${
                refreshing ? "animate-spin text-accentEmerald" : ""
              }`}
            />
          </button>
          <button
            type="button"
            disabled={servers.length === 0 || pinging}
            onClick={() => onPingAll(activeSub?.id)}
            title="Проверить пинг"
            className="w-10 h-10 rounded-full bg-surfaceElevated border border-borderSubtle hover:border-accentEmeraldRing/60 flex items-center justify-center text-accentEmerald disabled:opacity-40 transition"
          >
            <Activity className={`w-4 h-4 ${pinging ? "animate-pulse" : ""}`} />
          </button>
        </div>
      </div>

      {/* 3 Action Pills */}
      <div className="grid grid-cols-3 gap-3">
        <button
          type="button"
          onClick={() => onOpenImport("url")}
          className="flex items-center justify-center gap-2 rounded-full bg-accentEmeraldContainer border border-accentEmeraldRing/60 hover:border-accentEmerald py-2.5 px-4 text-sm font-medium text-accentEmerald transition"
        >
          <Plus className="w-4 h-4" />
          <span>Добавить</span>
        </button>
        <button
          type="button"
          onClick={() => onOpenImport("raw")}
          className="flex items-center justify-center gap-2 rounded-full bg-surfaceCard border border-borderSubtle hover:bg-surfaceElevated py-2.5 px-4 text-sm font-medium text-textPrimary transition"
        >
          <Clipboard className="w-4 h-4 text-textSecondary" />
          <span>Вставить</span>
        </button>
        <button
          type="button"
          onClick={() => onOpenImport("file")}
          className="flex items-center justify-center gap-2 rounded-full bg-surfaceCard border border-borderSubtle hover:bg-surfaceElevated py-2.5 px-4 text-sm font-medium text-textPrimary transition"
        >
          <FileUp className="w-4 h-4 text-textSecondary" />
          <span>Импорт .conf</span>
        </button>
      </div>
    </div>
  );
};
