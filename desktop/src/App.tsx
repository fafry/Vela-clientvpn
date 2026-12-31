import React, { useCallback, useEffect, useRef, useState } from "react";
import { api } from "./api";
import type {
  AppSnapshot,
  AwgEditParams,
  DesktopSettings,
  LogEntry,
  NavTab,
} from "./types";
import { NavBar } from "./components/NavBar";
import { ImportModal, type ImportMode } from "./components/ImportModal";
import { HomeView } from "./views/HomeView";
import { ServersView } from "./views/ServersView";
import { LogsView } from "./views/LogsView";
import { SettingsView } from "./views/SettingsView";

export const App: React.FC = () => {
  const [tab, setTab] = useState<NavTab>("home");
  const [snapshot, setSnapshot] = useState<AppSnapshot | null>(null);
  const [logs, setLogs] = useState<LogEntry[]>([]);
  const [busy, setBusy] = useState(false);
  const [pinging, setPinging] = useState(false);
  const [refreshing, setRefreshing] = useState(false);
  const [importMode, setImportMode] = useState<ImportMode | null>(null);
  const [toast, setToast] = useState<string | null>(null);

  const pendingLogsRef = useRef<LogEntry[]>([]);
  const flushTimerRef = useRef<number | null>(null);
  const toastTimerRef = useRef<number | null>(null);

  const flushLogs = useCallback(() => {
    flushTimerRef.current = null;
    if (pendingLogsRef.current.length === 0) return;
    const batch = pendingLogsRef.current;
    pendingLogsRef.current = [];
    setLogs((prev) => {
      const next = prev.concat(batch);
      return next.length > 1000 ? next.slice(next.length - 1000) : next;
    });
  }, []);

  const showToast = useCallback((msg: string) => {
    if (toastTimerRef.current !== null) {
      window.clearTimeout(toastTimerRef.current);
    }
    setToast(msg);
    toastTimerRef.current = window.setTimeout(() => {
      toastTimerRef.current = null;
      setToast(null);
    }, 3200);
  }, []);

  const handleClearLogs = useCallback(async () => {
    pendingLogsRef.current = [];
    if (flushTimerRef.current !== null) {
      window.clearTimeout(flushTimerRef.current);
      flushTimerRef.current = null;
    }
    await api.clearLogs();
    setLogs([]);
  }, []);

  const handleExportLogs = useCallback(() => api.exportLogsText(), []);

  useEffect(() => {
    let mounted = true;
    api
      .getSnapshot()
      .then((snap) => {
        if (!mounted) return;
        setSnapshot(snap);
        setLogs(snap.logs);
      })
      .catch((err) => {
        if (!mounted) return;
        showToast(err instanceof Error ? err.message : String(err));
      });

    const cleanups: (() => void)[] = [];
    api
      .onLog((entry) => {
        pendingLogsRef.current.push(entry);
        if (flushTimerRef.current === null) {
          flushTimerRef.current = window.setTimeout(flushLogs, 150);
        }
      })
      .then((fn) => {
        if (!mounted) fn();
        else cleanups.push(fn);
      })
      .catch(() => {});

    api
      .onStatus((vpn) => {
        setSnapshot((prev) => (prev ? { ...prev, vpn } : prev));
      })
      .then((fn) => {
        if (!mounted) fn();
        else cleanups.push(fn);
      })
      .catch(() => {});

    api
      .onStats((stats) => {
        setSnapshot((prev) => (prev ? { ...prev, stats } : prev));
      })
      .then((fn) => {
        if (!mounted) fn();
        else cleanups.push(fn);
      })
      .catch(() => {});

    return () => {
      mounted = false;
      if (flushTimerRef.current !== null) {
        window.clearTimeout(flushTimerRef.current);
        flushTimerRef.current = null;
      }
      if (toastTimerRef.current !== null) {
        window.clearTimeout(toastTimerRef.current);
        toastTimerRef.current = null;
      }
      pendingLogsRef.current = [];
      cleanups.forEach((fn) => fn());
    };
  }, [flushLogs, showToast]);

  if (!snapshot) {
    return (
      <div className="h-full w-full bg-bgOled flex items-center justify-center text-textSecondary text-sm">
        Загрузка Vela...
      </div>
    );
  }

  const handleToggleConnect = async () => {
    setBusy(true);
    try {
      const vpn =
        snapshot.vpn.state === "connected" || snapshot.vpn.state === "paused"
          ? await api.disconnectVpn()
          : await api.connectVpn();
      setSnapshot((prev) => (prev ? { ...prev, vpn } : prev));
    } catch (err) {
      showToast(err instanceof Error ? err.message : String(err));
    } finally {
      setBusy(false);
    }
  };

  const handleTogglePause = async () => {
    try {
      const vpn = await api.togglePause();
      setSnapshot((prev) => (prev ? { ...prev, vpn } : prev));
    } catch (err) {
      showToast(err instanceof Error ? err.message : String(err));
    }
  };

  const handleImportUrl = async (url: string, name?: string) => {
    setBusy(true);
    try {
      const next = await api.importSubscriptionUrl(url, name);
      setSnapshot(next);
      showToast("Подписка импортирована");
    } catch (err) {
      showToast(err instanceof Error ? err.message : String(err));
      throw err;
    } finally {
      setBusy(false);
    }
  };

  const handleImportRaw = async (text: string, label?: string) => {
    setBusy(true);
    try {
      const next = await api.importRawText(text, label);
      setSnapshot(next);
      showToast("Импорт выполнен");
    } catch (err) {
      showToast(err instanceof Error ? err.message : String(err));
      throw err;
    } finally {
      setBusy(false);
    }
  };

  const handleRefreshSub = async (subId: string) => {
    setRefreshing(true);
    try {
      const next = await api.refreshSubscription(subId);
      setSnapshot(next);
      showToast("Подписка обновлена");
    } catch (err) {
      showToast(err instanceof Error ? err.message : String(err));
    } finally {
      setRefreshing(false);
    }
  };

  const handlePingAll = async (subId?: string) => {
    setPinging(true);
    try {
      const next = await api.pingServers(subId);
      setSnapshot(next);
    } catch (err) {
      showToast(err instanceof Error ? err.message : String(err));
    } finally {
      setPinging(false);
    }
  };

  const handleSaveSettings = async (settings: DesktopSettings) => {
    try {
      const next = await api.updateSettings(settings);
      setSnapshot(next);
    } catch (err) {
      showToast(err instanceof Error ? err.message : String(err));
    }
  };

  const handleEmergencyReset = async () => {
    try {
      const vpn = await api.resetNetworkEmergency();
      setSnapshot((prev) => (prev ? { ...prev, vpn } : prev));
      showToast("Сеть, Kill Switch и прокси сброшены");
    } catch (err) {
      showToast(err instanceof Error ? err.message : String(err));
    }
  };

  const handleSaveAwg = async (serverId: string, params: AwgEditParams) => {
    const next = await api.updateServerAwgParams(serverId, params);
    setSnapshot(next);
    showToast("Параметры WireGuard / AmneziaWG сохранены");
  };

  return (
    <div className="relative h-full w-full bg-bgOled text-textPrimary overflow-hidden">
      <div className="oled-corner-glow" />

      <main className="relative z-10 h-full overflow-y-auto">
        {tab === "home" && (
          <HomeView
            snapshot={snapshot}
            busy={busy}
            pinging={pinging}
            refreshing={refreshing}
            onToggleConnect={handleToggleConnect}
            onTogglePause={handleTogglePause}
            onOpenServers={() => setTab("servers")}
            onOpenImport={(mode) => setImportMode(mode)}
            onRefreshSub={handleRefreshSub}
            onPingAll={handlePingAll}
          />
        )}
        {tab === "servers" && (
          <ServersView
            snapshot={snapshot}
            pinging={pinging}
            onSelect={async (id) => {
              try {
                setSnapshot(await api.selectServer(id));
              } catch (err) {
                showToast(err instanceof Error ? err.message : String(err));
              }
            }}
            onToggleFavorite={async (id) => {
              try {
                setSnapshot(await api.toggleFavorite(id));
              } catch (err) {
                showToast(err instanceof Error ? err.message : String(err));
              }
            }}
            onDelete={async (id) => {
              try {
                setSnapshot(await api.deleteServer(id));
              } catch (err) {
                showToast(err instanceof Error ? err.message : String(err));
              }
            }}
            onPingAll={() => handlePingAll()}
            onSetChain={async (id) => {
              try {
                setSnapshot(await api.setChainServer(id));
              } catch (err) {
                showToast(err instanceof Error ? err.message : String(err));
              }
            }}
            onToggleTechDetails={(val) =>
              handleSaveSettings({
                ...snapshot.settings,
                showTechnicalDetails: val,
              })
            }
            onOpenImport={(mode) => setImportMode(mode)}
            onLoadAwg={api.getServerAwgParams}
            onRevealAwgKeys={api.revealServerAwgKeys}
            onSaveAwg={handleSaveAwg}
          />
        )}
        {tab === "logs" && (
          <LogsView
            logs={logs}
            onClear={handleClearLogs}
            onExport={handleExportLogs}
          />
        )}
        {tab === "settings" && (
          <SettingsView
            snapshot={snapshot}
            onSaveSettings={handleSaveSettings}
            onEmergencyReset={handleEmergencyReset}
            onNotify={showToast}
            onReplaceSnapshot={setSnapshot}
          />
        )}
      </main>

      <NavBar
        active={tab}
        onChange={setTab}
        connected={snapshot.vpn.state === "connected"}
      />

      {importMode && (
        <ImportModal
          mode={importMode}
          busy={busy}
          onClose={() => setImportMode(null)}
          onImportUrl={handleImportUrl}
          onImportRaw={handleImportRaw}
        />
      )}

      {toast && (
        <div className="fixed top-4 left-1/2 -translate-x-1/2 z-50 rounded-full bg-surfaceElevated border border-accentEmeraldRing/60 px-4 py-2 text-xs text-textPrimary shadow-xl">
          {toast}
        </div>
      )}
    </div>
  );
};

export default App;
