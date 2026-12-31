import React, { useEffect, useState } from "react";
import {
  Shield,
  Info,
  Sliders,
  Radio,
  AppWindow,
  RotateCcw,
  Plus,
  X,
  Route,
  Copy,
  Download,
  Upload,
  Stethoscope,
  RefreshCw,
  Loader2,
  AlertTriangle,
} from "lucide-react";
import type {
  AppSnapshot,
  DesktopSettings,
  DesktopUpdateInfo,
  DiagnosticsSnapshot,
  RoutingProfile,
  ServiceStatus,
} from "../types";
import { api } from "../api";

interface SettingsViewProps {
  snapshot: AppSnapshot;
  onSaveSettings: (next: DesktopSettings) => Promise<void>;
  onEmergencyReset: () => Promise<void>;
  onNotify: (msg: string) => void;
  onReplaceSnapshot: (next: AppSnapshot) => void;
}

const Toggle: React.FC<{
  checked: boolean;
  disabled?: boolean;
  onChange: (val: boolean) => void;
}> = ({ checked, disabled, onChange }) => (
  <button
    type="button"
    role="switch"
    disabled={disabled}
    aria-checked={checked}
    onClick={() => onChange(!checked)}
    className={`relative w-11 h-6 rounded-full transition-colors disabled:opacity-40 ${
      checked ? "bg-accentEmerald" : "bg-[#262C28]"
    }`}
  >
    <span
      className={`absolute top-0.5 w-5 h-5 rounded-full transition-transform ${
        checked ? "left-[22px] bg-[#060A07]" : "left-0.5 bg-[#8E9A93]"
      }`}
    />
  </button>
);

const BROWSER_PRESET = [
  "chrome.exe",
  "msedge.exe",
  "firefox.exe",
  "opera.exe",
  "yandex.exe",
];
const GAMING_PRESET = [
  "discord.exe",
  "steam.exe",
  "epicgameslauncher.exe",
  "telegram.exe",
];

const ROUTING_TEMPLATES = [
  { id: "default", label: "По умолчанию" },
  { id: "tpl_home", label: "Дом" },
  { id: "tpl_work", label: "Работа" },
  { id: "tpl_games", label: "Игры" },
];

export const SettingsView: React.FC<SettingsViewProps> = ({
  snapshot,
  onSaveSettings,
  onEmergencyReset,
  onNotify,
  onReplaceSnapshot,
}) => {
  const {
    settings,
    appVersion,
    platform,
    servers,
    selectedServerId,
    routingProfiles,
    activeRoutingProfileId,
  } = snapshot;
  const [portInput, setPortInput] = useState(String(settings.proxyPort));
  const [savedHint, setSavedHint] = useState(false);
  const [svc, setSvc] = useState<ServiceStatus | null>(null);
  const [svcBusy, setSvcBusy] = useState(false);
  const [svcError, setSvcError] = useState<string | null>(null);
  const [appInput, setAppInput] = useState("");
  const [procPicker, setProcPicker] = useState<string[] | null>(null);
  const [procLoading, setProcLoading] = useState(false);

  // Routing state
  const [importPreview, setImportPreview] = useState<{
    raw: string;
    profile: RoutingProfile;
  } | null>(null);

  // Backup state
  const [backupIncludeUrls, setBackupIncludeUrls] = useState(true);
  const [backupEncrypt, setBackupEncrypt] = useState(true);
  const [backupPassword, setBackupPassword] = useState("");
  const [backupBusy, setBackupBusy] = useState(false);

  // Diagnostics state
  const [diag, setDiag] = useState<DiagnosticsSnapshot | null>(null);
  const [diagBusy, setDiagBusy] = useState(false);

  // Updater state
  const [updateInfo, setUpdateInfo] = useState<DesktopUpdateInfo | null>(null);
  const [updateBusy, setUpdateBusy] = useState(false);

  const isAwgSelected =
    servers.find((s) => s.id === selectedServerId)?.protocol === "wireguard";

  const activeProfile =
    routingProfiles.find((p) => p.id === activeRoutingProfileId) ??
    routingProfiles[0];

  useEffect(() => {
    let active = true;
    api
      .getServiceStatus()
      .then((s) => {
        if (active) setSvc(s);
      })
      .catch(() => {});
    return () => {
      active = false;
    };
  }, []);

  const patch = async (partial: Partial<DesktopSettings>) => {
    await onSaveSettings({ ...settings, ...partial });
    setSavedHint(true);
    window.setTimeout(() => setSavedHint(false), 1200);
  };

  const applyPort = async () => {
    const parsed = Number(portInput);
    if (!Number.isInteger(parsed) || parsed < 1024 || parsed >= 65535) {
      setPortInput(String(settings.proxyPort));
      return;
    }
    await patch({ proxyPort: parsed });
  };

  const handleInstallService = async () => {
    setSvcBusy(true);
    setSvcError(null);
    try {
      const next = await api.installTunService();
      setSvc(next);
      onNotify(next.message);
    } catch (err) {
      const msg = err instanceof Error ? err.message : String(err);
      setSvcError(msg);
      onNotify(msg);
      api.getServiceStatus().then(setSvc).catch(() => {});
    } finally {
      setSvcBusy(false);
    }
  };

  const handleUninstallService = async () => {
    setSvcBusy(true);
    setSvcError(null);
    try {
      const next = await api.uninstallTunService();
      setSvc(next);
      onNotify("Служба TUN удалена");
    } catch (err) {
      const msg = err instanceof Error ? err.message : String(err);
      setSvcError(msg);
      onNotify(msg);
    } finally {
      setSvcBusy(false);
    }
  };

  const addApps = async (names: string[]) => {
    const merged = Array.from(
      new Set([
        ...settings.splitTunnelApps,
        ...names.map((n) => n.trim()).filter(Boolean),
      ]),
    );
    await patch({ splitTunnelApps: merged });
  };

  const removeApp = async (name: string) => {
    await patch({
      splitTunnelApps: settings.splitTunnelApps.filter((a) => a !== name),
    });
  };

  const openProcessPicker = async () => {
    setProcLoading(true);
    try {
      const list = await api.listRunningProcesses();
      setProcPicker(list);
    } catch (err) {
      onNotify(err instanceof Error ? err.message : String(err));
    } finally {
      setProcLoading(false);
    }
  };

  const handleSelectRoutingProfile = async (id: string) => {
    try {
      const next = await api.setActiveRoutingProfile(id, id);
      onReplaceSnapshot(next);
      onNotify("Профиль маршрутизации активирован");
    } catch (err) {
      onNotify(err instanceof Error ? err.message : String(err));
    }
  };

  const handleCopyRoutingUri = async () => {
    try {
      const id = activeProfile?.id ?? "default";
      const uri = await api.exportRoutingProfileUri(id);
      await navigator.clipboard.writeText(uri);
      onNotify("Ссылка vela://routing скопирована");
    } catch (err) {
      onNotify(err instanceof Error ? err.message : String(err));
    }
  };

  const handlePreviewRoutingClipboard = async () => {
    try {
      const raw = await navigator.clipboard.readText();
      const profile = await api.previewRoutingProfile(raw);
      setImportPreview({ raw, profile });
    } catch (err) {
      onNotify(err instanceof Error ? err.message : String(err));
    }
  };

  const handleConfirmRoutingImport = async () => {
    if (!importPreview) return;
    try {
      const next = await api.importRoutingProfile(importPreview.raw);
      onReplaceSnapshot(next);
      setImportPreview(null);
      onNotify("Профиль маршрутизации импортирован");
    } catch (err) {
      onNotify(err instanceof Error ? err.message : String(err));
    }
  };

  const handleExportBackup = async () => {
    if (backupEncrypt && !backupPassword.trim()) {
      onNotify("Введите пароль для AES-256 шифрования");
      return;
    }
    setBackupBusy(true);
    try {
      const json = await api.exportBackupJson(
        backupIncludeUrls,
        backupEncrypt ? backupPassword : undefined,
      );
      const blob = new Blob([json], { type: "application/octet-stream" });
      const url = URL.createObjectURL(blob);
      const a = document.createElement("a");
      a.href = url;
      const dateStr = new Date().toISOString().slice(0, 10).replace(/-/g, "");
      a.download = `vela-backup-${dateStr}.velabackup`;
      a.click();
      window.setTimeout(() => URL.revokeObjectURL(url), 1000);
      onNotify("Резервная копия создана");
    } catch (err) {
      onNotify(err instanceof Error ? err.message : String(err));
    } finally {
      setBackupBusy(false);
    }
  };

  const handleImportBackupFile = async (
    e: React.ChangeEvent<HTMLInputElement>,
  ) => {
    const file = e.target.files?.[0];
    e.target.value = "";
    if (!file) return;
    if (file.size > 16 * 1024 * 1024) {
      onNotify("Файл резервной копии превышает лимит 16 МБ");
      return;
    }
    setBackupBusy(true);
    try {
      const raw = await file.text();
      const encrypted = await api.isBackupEncrypted(raw);
      if (encrypted && !backupPassword.trim()) {
        onNotify("Копия зашифрована — введите пароль и повторите выбор файла");
        return;
      }
      const [next, summary] = await api.importBackupJson(
        raw,
        encrypted ? backupPassword : undefined,
      );
      onReplaceSnapshot(next);
      onNotify(
        `Восстановлено: подписок ${summary.subscriptionsRestored}, узлов ${summary.manualNodesRestored}, профилей ${summary.routingProfilesRestored}`,
      );
    } catch (err) {
      onNotify(err instanceof Error ? err.message : String(err));
    } finally {
      setBackupBusy(false);
    }
  };

  const handleRunDiagnostics = async () => {
    setDiagBusy(true);
    try {
      const result = await api.runNetworkDiagnostics();
      setDiag(result);
    } catch (err) {
      onNotify(err instanceof Error ? err.message : String(err));
    } finally {
      setDiagBusy(false);
    }
  };

  const handleCopyDiagnostics = async () => {
    if (!diag) return;
    try {
      await navigator.clipboard.writeText(diag.sanitizedReport);
      onNotify("Очищенный отчёт скопирован");
    } catch {
      onNotify("Не удалось скопировать отчёт");
    }
  };

  const handleSaveDiagnostics = () => {
    if (!diag) return;
    const blob = new Blob([diag.sanitizedReport], {
      type: "text/plain;charset=utf-8",
    });
    const url = URL.createObjectURL(blob);
    const a = document.createElement("a");
    a.href = url;
    a.download = "vela-diagnostics.txt";
    a.click();
    window.setTimeout(() => URL.revokeObjectURL(url), 1000);
  };

  const handleCheckUpdates = async () => {
    setUpdateBusy(true);
    try {
      const info = await api.checkDesktopUpdate();
      setUpdateInfo(info);
    } catch (err) {
      onNotify(err instanceof Error ? err.message : String(err));
    } finally {
      setUpdateBusy(false);
    }
  };

  const countDirect = activeProfile
    ? activeProfile.directDomains.length + activeProfile.directIps.length
    : 0;
  const countProxy = activeProfile
    ? activeProfile.proxyDomains.length + activeProfile.proxyIps.length
    : 0;
  const countBlock = activeProfile
    ? activeProfile.blockDomains.length + activeProfile.blockIps.length
    : 0;

  return (
    <div className="max-w-3xl mx-auto px-6 pt-5 pb-28 flex flex-col gap-4">
      <div className="flex items-center justify-between">
        <div>
          <h1 className="text-xl font-bold text-textPrimary">Настройки</h1>
          <p className="text-xs text-textSecondary mt-0.5">
            Режим сети, маршрутизация, копии, диагностика и обновления
          </p>
        </div>
        {savedHint && (
          <span className="rounded-full bg-accentEmeraldContainer border border-accentEmeraldRing/60 px-3 py-1 text-xs text-accentEmerald">
            Сохранено
          </span>
        )}
      </div>

      {/* Network mode & TUN service */}
      <section className="rounded-2xl bg-surfaceCard border border-borderSubtle p-4 space-y-3">
        <div className="flex items-center gap-2 text-sm font-semibold text-textPrimary">
          <Radio className="w-4 h-4 text-accentEmerald" />
          <span>Режим сети</span>
        </div>

        <div className="grid grid-cols-2 gap-3">
          <button
            type="button"
            onClick={() => patch({ networkMode: "system_proxy" })}
            className={`text-left rounded-xl p-3.5 border transition ${
              settings.networkMode === "system_proxy"
                ? "bg-accentEmeraldContainer border-accentEmeraldRing/70"
                : "bg-surfaceElevated/40 border-borderSubtle hover:border-accentEmeraldRing/40"
            }`}
          >
            <div className="flex items-center justify-between">
              <span
                className={`text-sm font-semibold ${
                  settings.networkMode === "system_proxy"
                    ? "text-accentEmerald"
                    : "text-textPrimary"
                }`}
              >
                Системный прокси
              </span>
              <span
                className={`w-2 h-2 rounded-full ${
                  settings.networkMode === "system_proxy"
                    ? "bg-accentEmerald"
                    : "bg-[#56625B]"
                }`}
              />
            </div>
            <p className="text-xs text-textSecondary mt-1">
              Без прав администратора (SOCKS5 + HTTP на 127.0.0.1)
            </p>
          </button>

          <button
            type="button"
            onClick={() => patch({ networkMode: "tun" })}
            className={`text-left rounded-xl p-3.5 border transition ${
              settings.networkMode === "tun"
                ? "bg-accentEmeraldContainer border-accentEmeraldRing/70"
                : "bg-surfaceElevated/40 border-borderSubtle hover:border-accentEmeraldRing/40"
            }`}
          >
            <div className="flex items-center justify-between">
              <span
                className={`text-sm font-semibold ${
                  settings.networkMode === "tun"
                    ? "text-accentEmerald"
                    : "text-textPrimary"
                }`}
              >
                TUN-режим
              </span>
              <span
                className={`w-2 h-2 rounded-full ${
                  settings.networkMode === "tun"
                    ? "bg-accentEmerald"
                    : "bg-[#56625B]"
                }`}
              />
            </div>
            <p className="text-xs text-textSecondary mt-1">
              Весь трафик ОС · Xray (Wintun/Linux) и AmneziaWG
            </p>
          </button>
        </div>

        {settings.networkMode === "tun" && (
          <div className="rounded-xl bg-surfaceElevated/70 border border-borderSubtle p-3 space-y-2.5">
            <div className="flex items-center justify-between gap-3">
              <div className="min-w-0">
                <p className="text-xs font-medium text-textPrimary">
                  Служба TUN (без UAC при каждом запуске)
                </p>
                <p className="text-[11px] text-textSecondary mt-0.5">
                  {svcBusy
                    ? "Выполнение операции со службой (подтвердите запрос UAC)..."
                    : svc
                    ? svc.message
                    : "Проверка состояния службы..."}
                </p>
              </div>
              {svc?.ipcReachable ? (
                <button
                  type="button"
                  disabled={svcBusy}
                  onClick={handleUninstallService}
                  className="shrink-0 flex items-center gap-1.5 rounded-full bg-surfaceCard border border-borderSubtle hover:border-dangerCoral/50 px-3 py-1.5 text-xs text-textSecondary hover:text-dangerCoral disabled:opacity-60"
                >
                  {svcBusy && <Loader2 className="w-3.5 h-3.5 animate-spin" />}
                  <span>{svcBusy ? "Удаление..." : "Удалить"}</span>
                </button>
              ) : (
                <button
                  type="button"
                  disabled={svcBusy}
                  onClick={handleInstallService}
                  className="shrink-0 flex items-center gap-1.5 rounded-full bg-accentEmeraldContainer border border-accentEmeraldRing/60 hover:border-accentEmerald px-3.5 py-1.5 text-xs font-medium text-accentEmerald disabled:opacity-60"
                >
                  {svcBusy && <Loader2 className="w-3.5 h-3.5 animate-spin" />}
                  <span>{svcBusy ? "Установка..." : "Установить службу TUN"}</span>
                </button>
              )}
            </div>

            {svcError && (
              <div className="rounded-lg bg-dangerCoral/10 border border-dangerCoral/30 px-3 py-2 flex items-start justify-between gap-2">
                <div className="flex items-start gap-2 min-w-0">
                  <AlertTriangle className="w-3.5 h-3.5 text-dangerCoral shrink-0 mt-0.5" />
                  <p className="text-[11px] text-dangerCoral break-words select-text">
                    {svcError}
                  </p>
                </div>
                <button
                  type="button"
                  onClick={() => setSvcError(null)}
                  className="text-dangerCoral/70 hover:text-dangerCoral shrink-0"
                  aria-label="Скрыть ошибку"
                >
                  <X className="w-3.5 h-3.5" />
                </button>
              </div>
            )}
          </div>
        )}

        {settings.networkMode === "system_proxy" && (
          <div className="flex items-center justify-between pt-2 border-t border-dividerHairline">
            <div>
              <p className="text-sm text-textPrimary">
                Автоматически включать системный прокси
              </p>
              <p className="text-xs text-textSecondary">
                С сохранением и гарантированным откатом прежних настроек
              </p>
            </div>
            <Toggle
              checked={settings.systemProxyEnabled}
              onChange={(v) => patch({ systemProxyEnabled: v })}
            />
          </div>
        )}
      </section>

      {/* Routing profiles (vela://routing) */}
      <section className="rounded-2xl bg-surfaceCard border border-borderSubtle p-4 space-y-3">
        <div className="flex items-center gap-2 text-sm font-semibold text-textPrimary">
          <Route className="w-4 h-4 text-accentEmerald" />
          <span>Маршрутизация (vela://routing)</span>
        </div>

        <div className="flex flex-wrap gap-2">
          {ROUTING_TEMPLATES.map((tpl) => {
            const active =
              (activeRoutingProfileId ?? "default") === tpl.id;
            return (
              <button
                key={tpl.id}
                type="button"
                onClick={() => handleSelectRoutingProfile(tpl.id)}
                className={`rounded-full px-3.5 py-1.5 text-xs font-medium border transition ${
                  active
                    ? "bg-accentEmeraldContainer border-accentEmeraldRing/70 text-accentEmerald"
                    : "bg-surfaceElevated/40 border-borderSubtle text-textSecondary hover:text-textPrimary"
                }`}
              >
                {tpl.label}
              </button>
            );
          })}
        </div>

        <p className="text-xs text-textSecondary tabular-nums">
          Активный профиль:{" "}
          <span className="text-textPrimary font-medium">
            {activeProfile?.name ?? "По умолчанию"}
          </span>{" "}
          · Direct: {countDirect} · Proxy: {countProxy} · Block: {countBlock}
        </p>

        <div className="flex flex-wrap gap-2">
          <button
            type="button"
            onClick={handleCopyRoutingUri}
            className="flex items-center gap-1.5 rounded-full bg-surfaceElevated border border-borderSubtle hover:border-accentEmeraldRing/60 px-3.5 py-1.5 text-xs text-textPrimary"
          >
            <Copy className="w-3.5 h-3.5 text-accentEmerald" />
            <span>Копировать vela://routing</span>
          </button>
          <button
            type="button"
            onClick={handlePreviewRoutingClipboard}
            className="flex items-center gap-1.5 rounded-full bg-accentEmeraldContainer border border-accentEmeraldRing/60 px-3.5 py-1.5 text-xs text-accentEmerald"
          >
            <Upload className="w-3.5 h-3.5" />
            <span>Импорт из буфера</span>
          </button>
        </div>

        {importPreview && (
          <div className="rounded-xl bg-surfaceElevated border border-accentEmeraldRing/50 p-3 space-y-2">
            <p className="text-xs text-textPrimary font-medium">
              Предпросмотр: «{importPreview.profile.name}»
            </p>
            <p className="text-[11px] text-textSecondary tabular-nums">
              Direct:{" "}
              {importPreview.profile.directDomains.length +
                importPreview.profile.directIps.length}{" "}
              · Proxy:{" "}
              {importPreview.profile.proxyDomains.length +
                importPreview.profile.proxyIps.length}{" "}
              · Block:{" "}
              {importPreview.profile.blockDomains.length +
                importPreview.profile.blockIps.length}
            </p>
            <div className="flex gap-2 justify-end">
              <button
                type="button"
                onClick={() => setImportPreview(null)}
                className="rounded-full px-3 py-1 text-xs text-textSecondary hover:text-textPrimary"
              >
                Отмена
              </button>
              <button
                type="button"
                onClick={handleConfirmRoutingImport}
                className="rounded-full bg-accentEmerald text-textOnAccent font-semibold px-3.5 py-1 text-xs"
              >
                Импортировать
              </button>
            </div>
          </div>
        )}
      </section>

      {/* Backup (.velabackup) */}
      <section className="rounded-2xl bg-surfaceCard border border-borderSubtle p-4 space-y-3">
        <div className="flex items-center gap-2 text-sm font-semibold text-textPrimary">
          <Download className="w-4 h-4 text-accentEmerald" />
          <span>Резервная копия (.velabackup)</span>
        </div>

        <div className="flex items-center justify-between">
          <span className="text-xs text-textPrimary">Ссылки подписок</span>
          <Toggle
            checked={backupIncludeUrls}
            onChange={setBackupIncludeUrls}
          />
        </div>
        <div className="flex items-center justify-between">
          <span className="text-xs text-textPrimary">
            Защитить паролем AES-256-GCM
          </span>
          <Toggle checked={backupEncrypt} onChange={setBackupEncrypt} />
        </div>

        <input
          type="password"
          value={backupPassword}
          onChange={(e) => setBackupPassword(e.target.value)}
          placeholder="Пароль для шифрования / расшифровки"
          className="w-full rounded-xl bg-surfaceElevated border border-borderSubtle px-3 py-2 text-xs text-textPrimary focus:outline-none focus:border-accentEmeraldRing"
        />

        <div className="flex flex-wrap gap-2">
          <button
            type="button"
            disabled={backupBusy}
            onClick={handleExportBackup}
            className="rounded-full bg-accentEmerald text-textOnAccent font-semibold px-4 py-2 text-xs disabled:opacity-50"
          >
            Создать копию
          </button>
          <label className="cursor-pointer rounded-full bg-surfaceElevated border border-borderSubtle hover:border-accentEmeraldRing/60 px-4 py-2 text-xs text-textPrimary">
            Восстановить из файла
            <input
              type="file"
              accept=".velabackup,.json"
              onChange={handleImportBackupFile}
              className="hidden"
            />
          </label>
        </div>
      </section>

      {/* Network Diagnostics */}
      <section className="rounded-2xl bg-surfaceCard border border-borderSubtle p-4 space-y-3">
        <div className="flex items-center justify-between">
          <div className="flex items-center gap-2 text-sm font-semibold text-textPrimary">
            <Stethoscope className="w-4 h-4 text-accentEmerald" />
            <span>Диагностика сети</span>
          </div>
          <button
            type="button"
            disabled={diagBusy}
            onClick={handleRunDiagnostics}
            className="rounded-full bg-accentEmeraldContainer border border-accentEmeraldRing/60 hover:border-accentEmerald px-3.5 py-1.5 text-xs font-medium text-accentEmerald disabled:opacity-50"
          >
            {diagBusy ? "Проверка..." : "Запустить проверку"}
          </button>
        </div>

        {diag && (
          <>
            <div
              className={`rounded-xl border p-3 flex items-center gap-2.5 text-xs font-medium ${
                diag.overallStatus === "ok"
                  ? "bg-accentEmeraldContainer border-accentEmeraldRing/70 text-accentEmerald"
                  : diag.overallStatus === "warning"
                  ? "bg-warningAmber/10 border-warningAmber/40 text-warningAmber"
                  : "bg-dangerCoral/10 border-dangerCoral/40 text-dangerCoral"
              }`}
            >
              <span
                className={`w-2.5 h-2.5 rounded-full ${
                  diag.overallStatus === "ok"
                    ? "bg-accentEmerald"
                    : diag.overallStatus === "warning"
                    ? "bg-warningAmber"
                    : "bg-dangerCoral"
                }`}
              />
              <span>
                {diag.overallStatus === "ok"
                  ? "Все проверки пройдены"
                  : diag.overallStatus === "warning"
                  ? "Есть предупреждения"
                  : "Обнаружены проблемы сети"}
              </span>
            </div>

            <div className="grid grid-cols-1 md:grid-cols-2 gap-2.5">
              {diag.checks.map((c) => (
                <div
                  key={c.id}
                  className="rounded-xl bg-surfaceElevated/60 border border-borderSubtle p-3"
                >
                  <div className="flex items-center justify-between gap-2">
                    <span className="text-xs font-medium text-textPrimary">
                      {c.title}
                    </span>
                    <span
                      className={`text-[11px] tabular-nums ${
                        c.status === "ok"
                          ? "text-accentEmerald"
                          : c.status === "warning"
                          ? "text-warningAmber"
                          : "text-dangerCoral"
                      }`}
                    >
                      {c.latencyMs ? `${c.latencyMs} мс` : c.status}
                    </span>
                  </div>
                  <p className="text-[11px] text-textSecondary mt-1">
                    {c.summary}
                  </p>
                </div>
              ))}
            </div>

            <div className="flex items-center justify-between flex-wrap gap-2">
              <p className="text-[11px] text-textSecondary">
                Ключи, пароли и ссылки скрываются при экспорте.
              </p>
              <div className="flex gap-2">
                <button
                  type="button"
                  onClick={handleCopyDiagnostics}
                  className="rounded-full bg-surfaceElevated border border-borderSubtle px-3 py-1.5 text-xs text-textPrimary"
                >
                  Копировать
                </button>
                <button
                  type="button"
                  onClick={handleSaveDiagnostics}
                  className="rounded-full bg-surfaceElevated border border-borderSubtle px-3 py-1.5 text-xs text-textPrimary"
                >
                  Сохранить .txt
                </button>
              </div>
            </div>
          </>
        )}
      </section>

      {/* Security & Kill Switch */}
      <section className="rounded-2xl bg-surfaceCard border border-borderSubtle p-4 space-y-3">
        <div className="flex items-center gap-2 text-sm font-semibold text-textPrimary">
          <Shield className="w-4 h-4 text-accentEmerald" />
          <span>Безопасность</span>
        </div>

        <div className="flex items-center justify-between">
          <div>
            <p className="text-sm text-textPrimary">Kill Switch</p>
            <p className="text-xs text-textSecondary">
              {settings.networkMode === "tun"
                ? "Блокирует утечки трафика мимо TUN при обрыве (VelaKillSwitch_*)"
                : "Доступно только в TUN-режиме"}
            </p>
          </div>
          <Toggle
            checked={settings.killSwitchEnabled}
            disabled={settings.networkMode !== "tun"}
            onChange={(v) => patch({ killSwitchEnabled: v })}
          />
        </div>

        <div className="pt-2 border-t border-dividerHairline flex items-center justify-between gap-3">
          <div>
            <p className="text-xs text-textPrimary">Аварийное восстановление</p>
            <p className="text-[11px] text-textSecondary">
              Снимает правила Kill Switch и отключает системный прокси
            </p>
          </div>
          <button
            type="button"
            onClick={onEmergencyReset}
            className="shrink-0 flex items-center gap-1.5 rounded-full bg-dangerCoral/10 border border-dangerCoral/30 hover:bg-dangerCoral/20 px-3.5 py-1.5 text-xs font-medium text-dangerCoral transition"
          >
            <RotateCcw className="w-3.5 h-3.5" />
            <span>Сбросить сеть / Kill Switch</span>
          </button>
        </div>
      </section>

      {/* Split Tunneling */}
      <section className="rounded-2xl bg-surfaceCard border border-borderSubtle p-4 space-y-3">
        <div className="flex items-center justify-between">
          <div className="flex items-center gap-2 text-sm font-semibold text-textPrimary">
            <AppWindow className="w-4 h-4 text-accentEmerald" />
            <span>Приложения (Split Tunneling)</span>
          </div>
          <Toggle
            checked={settings.splitTunnelEnabled}
            disabled={isAwgSelected}
            onChange={(v) => patch({ splitTunnelEnabled: v })}
          />
        </div>

        <p className="rounded-xl bg-surfaceElevated/60 border border-borderSubtle px-3 py-2 text-[11px] text-textSecondary">
          Превью: фильтрация по процессам на уровне ОС сохраняет выбранные
          метаданные. Для боевого разделения трафика используйте профили
          маршрутизации по доменам и IP выше.
        </p>

        {isAwgSelected && (
          <p className="rounded-xl bg-warningAmber/10 border border-warningAmber/30 px-3 py-2 text-xs text-warningAmber">
            AmneziaWG работает в прямом L3-режиме без фильтрации по приложениям.
          </p>
        )}

        <div className="grid grid-cols-2 gap-2">
          <button
            type="button"
            onClick={() => patch({ splitTunnelMode: "all_except" })}
            className={`rounded-full py-1.5 text-xs font-medium border transition ${
              settings.splitTunnelMode === "all_except"
                ? "bg-accentEmeraldContainer border-accentEmeraldRing/60 text-accentEmerald"
                : "bg-surfaceElevated/40 border-borderSubtle text-textSecondary"
            }`}
          >
            Все, кроме выбранных
          </button>
          <button
            type="button"
            onClick={() => patch({ splitTunnelMode: "only_selected" })}
            className={`rounded-full py-1.5 text-xs font-medium border transition ${
              settings.splitTunnelMode === "only_selected"
                ? "bg-accentEmeraldContainer border-accentEmeraldRing/60 text-accentEmerald"
                : "bg-surfaceElevated/40 border-borderSubtle text-textSecondary"
            }`}
          >
            Только выбранные
          </button>
        </div>

        <div className="flex flex-wrap items-center gap-2">
          <button
            type="button"
            onClick={() => addApps(BROWSER_PRESET)}
            className="rounded-full bg-surfaceElevated border border-borderSubtle hover:border-accentEmeraldRing/50 px-3 py-1 text-[11px] text-textPrimary"
          >
            + Браузеры
          </button>
          <button
            type="button"
            onClick={() => addApps(GAMING_PRESET)}
            className="rounded-full bg-surfaceElevated border border-borderSubtle hover:border-accentEmeraldRing/50 px-3 py-1 text-[11px] text-textPrimary"
          >
            + Игры / Discord
          </button>
          <button
            type="button"
            disabled={procLoading}
            onClick={openProcessPicker}
            className="flex items-center gap-1.5 rounded-full bg-accentEmeraldContainer border border-accentEmeraldRing/60 px-3 py-1 text-[11px] text-accentEmerald disabled:opacity-60"
          >
            {procLoading && <Loader2 className="w-3 h-3 animate-spin" />}
            <span>
              {procLoading ? "Загрузка..." : "Выбрать из запущенных"}
            </span>
          </button>
        </div>

        <div className="flex items-center gap-2">
          <input
            type="text"
            value={appInput}
            onChange={(e) => setAppInput(e.target.value)}
            placeholder="Например: discord.exe или steam.exe"
            className="flex-1 rounded-xl bg-surfaceElevated border border-borderSubtle px-3 py-1.5 text-xs font-mono text-textPrimary focus:outline-none focus:border-accentEmeraldRing"
          />
          <button
            type="button"
            onClick={() => {
              if (!appInput.trim()) return;
              addApps([appInput]);
              setAppInput("");
            }}
            className="rounded-full bg-surfaceElevated border border-borderSubtle hover:border-accentEmeraldRing/60 px-3 py-1.5 text-xs text-textPrimary flex items-center gap-1"
          >
            <Plus className="w-3.5 h-3.5" />
            <span>Добавить</span>
          </button>
        </div>

        {settings.splitTunnelApps.length > 0 && (
          <div className="flex flex-wrap gap-1.5">
            {settings.splitTunnelApps.map((appName) => (
              <span
                key={appName}
                className="inline-flex items-center gap-1.5 rounded-full bg-surfaceElevated border border-borderSubtle px-2.5 py-1 text-[11px] font-mono text-textPrimary"
              >
                {appName}
                <button
                  type="button"
                  onClick={() => removeApp(appName)}
                  className="text-textSecondary hover:text-dangerCoral"
                >
                  <X className="w-3 h-3" />
                </button>
              </span>
            ))}
          </div>
        )}
      </section>

      {/* Local proxy & UI */}
      <section className="rounded-2xl bg-surfaceCard border border-borderSubtle p-4 space-y-4">
        <div className="flex items-center gap-2 text-sm font-semibold text-textPrimary">
          <Sliders className="w-4 h-4 text-accentEmerald" />
          <span>Локальный прокси и интерфейс</span>
        </div>

        <div className="flex items-center justify-between gap-4">
          <div>
            <p className="text-sm text-textPrimary">Базовый порт SOCKS5</p>
            <p className="text-xs text-textSecondary tabular-nums">
              HTTP прокси использует порт SOCKS5 + 1 ({settings.proxyPort + 1})
            </p>
          </div>
          <div className="flex items-center gap-2">
            <input
              type="number"
              min={1024}
              max={65534}
              value={portInput}
              onChange={(e) => setPortInput(e.target.value)}
              onBlur={applyPort}
              className="w-24 rounded-xl bg-surfaceElevated border border-borderSubtle px-3 py-1.5 text-sm font-mono text-textPrimary text-right tabular-nums focus:outline-none focus:border-accentEmeraldRing"
            />
            <button
              type="button"
              onClick={applyPort}
              className="rounded-full bg-surfaceElevated border border-borderSubtle hover:border-accentEmeraldRing/60 px-3 py-1.5 text-xs text-textPrimary"
            >
              OK
            </button>
          </div>
        </div>

        <div className="flex items-center justify-between pt-3 border-t border-dividerHairline">
          <div>
            <p className="text-sm text-textPrimary">Технические детали</p>
            <p className="text-xs text-textSecondary">
              Показывать хост, порт, транспорт и SNI в списке серверов
            </p>
          </div>
          <Toggle
            checked={settings.showTechnicalDetails}
            onChange={(v) => patch({ showTechnicalDetails: v })}
          />
        </div>
      </section>

      {/* About & Updates */}
      <section className="rounded-2xl bg-surfaceCard border border-borderSubtle p-4 space-y-3">
        <div className="flex items-center justify-between">
          <div className="flex items-center gap-2 text-sm font-semibold text-textPrimary">
            <Info className="w-4 h-4 text-accentEmerald" />
            <span>О приложении</span>
          </div>
          <button
            type="button"
            disabled={updateBusy}
            onClick={handleCheckUpdates}
            className="flex items-center gap-1.5 rounded-full bg-surfaceElevated border border-borderSubtle hover:border-accentEmeraldRing/60 px-3 py-1.5 text-xs text-textPrimary disabled:opacity-50"
          >
            <RefreshCw
              className={`w-3.5 h-3.5 ${updateBusy ? "animate-spin text-accentEmerald" : "text-accentEmerald"}`}
            />
            <span>Проверить обновления</span>
          </button>
        </div>

        <div className="flex items-center justify-between text-xs text-textSecondary">
          <span>Vela Desktop ({platform})</span>
          <span className="tabular-nums text-textPrimary">v{appVersion}</span>
        </div>

        {updateInfo && (
          <div className="rounded-xl bg-surfaceElevated/70 border border-borderSubtle p-3 text-xs">
            {updateInfo.updateAvailable ? (
              <div className="flex items-center justify-between gap-2">
                <span className="text-accentEmerald font-medium">
                  Доступна версия v{updateInfo.latestVersion}
                </span>
                <a
                  href={updateInfo.assetDownloadUrl ?? updateInfo.releaseUrl}
                  target="_blank"
                  rel="noreferrer"
                  className="text-accentEmerald underline"
                >
                  Скачать
                </a>
              </div>
            ) : (
              <span className="text-textSecondary">
                Установлена актуальная версия (v{updateInfo.currentVersion})
              </span>
            )}
          </div>
        )}

        <div className="rounded-xl border border-dividerHairline divide-y divide-dividerHairline text-xs">
          <div className="flex justify-between px-3 py-2">
            <span className="text-textSecondary">RustCore</span>
            <span className="font-mono text-textPrimary">shared (no-jni)</span>
          </div>
          <div className="flex justify-between px-3 py-2">
            <span className="text-textSecondary">Vela Desktop Daemon</span>
            <span className="font-mono text-textPrimary">Go sidecar + IPC</span>
          </div>
          <div className="flex justify-between px-3 py-2">
            <span className="text-textSecondary">Xray-core</span>
            <span className="font-mono text-textPrimary">v26.3.27</span>
          </div>
          <div className="flex justify-between px-3 py-2">
            <span className="text-textSecondary">AmneziaWG</span>
            <span className="font-mono text-textPrimary">amneziawg-go v1.0.4</span>
          </div>
        </div>
      </section>

      {procPicker && (
        <div className="fixed inset-0 z-50 flex items-center justify-center bg-black/80 p-4">
          <div className="w-full max-w-md max-h-[75vh] flex flex-col rounded-2xl bg-surfaceCard border border-borderSubtle p-4 shadow-2xl">
            <div className="flex items-center justify-between mb-3">
              <h3 className="text-sm font-semibold text-textPrimary">
                Запущенные процессы ({procPicker.length})
              </h3>
              <button
                type="button"
                onClick={() => setProcPicker(null)}
                className="w-8 h-8 rounded-full flex items-center justify-center text-textSecondary hover:text-textPrimary hover:bg-surfaceElevated"
              >
                <X className="w-4 h-4" />
              </button>
            </div>
            <div className="flex-1 overflow-y-auto divide-y divide-dividerHairline rounded-xl border border-borderSubtle bg-bgOled">
              {procPicker.map((name) => {
                const added = settings.splitTunnelApps.includes(name);
                return (
                  <button
                    key={name}
                    type="button"
                    onClick={() => {
                      if (added) removeApp(name);
                      else addApps([name]);
                    }}
                    className="w-full flex items-center justify-between px-3 py-2 text-xs font-mono hover:bg-surfaceElevated transition"
                  >
                    <span
                      className={
                        added ? "text-accentEmerald" : "text-textPrimary"
                      }
                    >
                      {name}
                    </span>
                    <span className="text-[11px] text-textSecondary">
                      {added ? "Добавлено" : "+"}
                    </span>
                  </button>
                );
              })}
            </div>
          </div>
        </div>
      )}
    </div>
  );
};
