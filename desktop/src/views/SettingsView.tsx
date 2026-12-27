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
} from "lucide-react";
import type { AppSnapshot, DesktopSettings, ServiceStatus } from "../types";
import { api } from "../api";

interface SettingsViewProps {
  snapshot: AppSnapshot;
  onSaveSettings: (next: DesktopSettings) => Promise<void>;
  onEmergencyReset: () => Promise<void>;
  onNotify: (msg: string) => void;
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

export const SettingsView: React.FC<SettingsViewProps> = ({
  snapshot,
  onSaveSettings,
  onEmergencyReset,
  onNotify,
}) => {
  const { settings, appVersion, platform, servers, selectedServerId } =
    snapshot;
  const [portInput, setPortInput] = useState(String(settings.proxyPort));
  const [savedHint, setSavedHint] = useState(false);
  const [svc, setSvc] = useState<ServiceStatus | null>(null);
  const [svcBusy, setSvcBusy] = useState(false);
  const [appInput, setAppInput] = useState("");
  const [procPicker, setProcPicker] = useState<string[] | null>(null);

  const isAwgSelected =
    servers.find((s) => s.id === selectedServerId)?.protocol === "wireguard";

  useEffect(() => {
    api.getServiceStatus().then(setSvc).catch(() => {});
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
    try {
      const next = await api.installTunService();
      setSvc(next);
      onNotify(next.message);
    } catch (err) {
      onNotify(err instanceof Error ? err.message : String(err));
    } finally {
      setSvcBusy(false);
    }
  };

  const handleUninstallService = async () => {
    setSvcBusy(true);
    try {
      const next = await api.uninstallTunService();
      setSvc(next);
      onNotify("Служба TUN удалена");
    } catch (err) {
      onNotify(err instanceof Error ? err.message : String(err));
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
    const list = await api.listRunningProcesses();
    setProcPicker(list);
  };

  return (
    <div className="max-w-3xl mx-auto px-6 pt-5 pb-28 flex flex-col gap-4">
      <div className="flex items-center justify-between">
        <div>
          <h1 className="text-xl font-bold text-textPrimary">Настройки</h1>
          <p className="text-xs text-textSecondary mt-0.5">
            Режим сети, служба TUN, безопасность и приложения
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
          <div className="rounded-xl bg-surfaceElevated/70 border border-borderSubtle p-3 flex items-center justify-between gap-3">
            <div className="min-w-0">
              <p className="text-xs font-medium text-textPrimary">
                Служба TUN (без UAC при каждом запуске)
              </p>
              <p className="text-[11px] text-textSecondary mt-0.5">
                {svc ? svc.message : "Проверка состояния службы..."}
              </p>
            </div>
            {svc?.ipcReachable ? (
              <button
                type="button"
                disabled={svcBusy}
                onClick={handleUninstallService}
                className="shrink-0 rounded-full bg-surfaceCard border border-borderSubtle hover:border-dangerCoral/50 px-3 py-1.5 text-xs text-textSecondary hover:text-dangerCoral"
              >
                Удалить
              </button>
            ) : (
              <button
                type="button"
                disabled={svcBusy}
                onClick={handleInstallService}
                className="shrink-0 rounded-full bg-accentEmeraldContainer border border-accentEmeraldRing/60 hover:border-accentEmerald px-3.5 py-1.5 text-xs font-medium text-accentEmerald"
              >
                {svcBusy ? "Установка..." : "Установить службу TUN"}
              </button>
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

        {isAwgSelected && (
          <p className="rounded-xl bg-warningAmber/10 border border-warningAmber/30 px-3 py-2 text-xs text-warningAmber">
            AmneziaWG работает в прямом L3-режиме без фильтрации по приложениям.
            Для Split Tunneling выберите узел Xray (VLESS / HY2 / Trojan / VMess / SS).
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
            onClick={openProcessPicker}
            className="rounded-full bg-accentEmeraldContainer border border-accentEmeraldRing/60 px-3 py-1 text-[11px] text-accentEmerald"
          >
            Выбрать из запущенных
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

      {/* Local proxy & interface */}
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

        <div className="flex items-center justify-between pt-3 border-t border-dividerHairline">
          <div>
            <p className="text-sm text-textPrimary">Профиль маршрутизации</p>
            <p className="text-xs text-textSecondary">
              Применяется генератором ядра rust-core
            </p>
          </div>
          <select
            value={settings.routingPreset}
            onChange={(e) => patch({ routingPreset: e.target.value })}
            className="rounded-xl bg-surfaceElevated border border-borderSubtle px-3 py-1.5 text-xs text-textPrimary focus:outline-none focus:border-accentEmeraldRing"
          >
            <option value="ALL_VPN">Весь трафик через VPN</option>
            <option value="BYPASS_LAN">Исключать локальные сети</option>
            <option value="BYPASS_RU">Обход РФ-ресурсов</option>
          </select>
        </div>
      </section>

      {/* About */}
      <section className="rounded-2xl bg-surfaceCard border border-borderSubtle p-4 space-y-2">
        <div className="flex items-center gap-2 text-sm font-semibold text-textPrimary">
          <Info className="w-4 h-4 text-accentEmerald" />
          <span>О приложении</span>
        </div>
        <div className="flex items-center justify-between text-xs text-textSecondary">
          <span>Vela Desktop (Tauri v2 · Emerald OLED)</span>
          <span className="tabular-nums text-textPrimary">v{appVersion}</span>
        </div>
        <div className="flex items-center justify-between text-xs text-textSecondary">
          <span>Платформа</span>
          <span className="text-textPrimary">{platform}</span>
        </div>
        <div className="flex items-center justify-between text-xs text-textSecondary">
          <span>Общее ядро</span>
          <span className="text-textPrimary font-mono">
            rust-core + vela-tun-core
          </span>
        </div>
      </section>

      {procPicker && (
        <div className="fixed inset-0 z-50 flex items-center justify-center bg-black/75 backdrop-blur-sm p-4">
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
                    <span className={added ? "text-accentEmerald" : "text-textPrimary"}>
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
