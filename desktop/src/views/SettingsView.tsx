import React, { useState } from "react";
import { Shield, Info, Sliders, Radio } from "lucide-react";
import type { AppSnapshot, DesktopSettings } from "../types";

interface SettingsViewProps {
  snapshot: AppSnapshot;
  onSaveSettings: (next: DesktopSettings) => Promise<void>;
}

const Toggle: React.FC<{ checked: boolean; onChange: (val: boolean) => void }> = ({
  checked,
  onChange,
}) => (
  <button
    type="button"
    role="switch"
    aria-checked={checked}
    onClick={() => onChange(!checked)}
    className={`relative w-11 h-6 rounded-full transition-colors ${
      checked ? "bg-accentEmerald" : "bg-[#262C28]"
    }`}
  >
    <span
      className={`absolute top-0.5 w-5 h-5 rounded-full transition-transform ${
        checked
          ? "left-[22px] bg-[#060A07]"
          : "left-0.5 bg-[#8E9A93]"
      }`}
    />
  </button>
);

export const SettingsView: React.FC<SettingsViewProps> = ({
  snapshot,
  onSaveSettings,
}) => {
  const { settings, appVersion, platform } = snapshot;
  const [portInput, setPortInput] = useState(String(settings.proxyPort));
  const [savedHint, setSavedHint] = useState(false);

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

  return (
    <div className="max-w-3xl mx-auto px-6 pt-5 pb-28 flex flex-col gap-4">
      <div className="flex items-center justify-between">
        <div>
          <h1 className="text-xl font-bold text-textPrimary">Настройки</h1>
          <p className="text-xs text-textSecondary mt-0.5">
            Параметры прокси, интерфейса и безопасности
          </p>
        </div>
        {savedHint && (
          <span className="rounded-full bg-accentEmeraldContainer border border-accentEmeraldRing/60 px-3 py-1 text-xs text-accentEmerald">
            Сохранено
          </span>
        )}
      </div>

      {/* Network mode */}
      <section className="rounded-2xl bg-surfaceCard border border-borderSubtle p-4 space-y-3">
        <div className="flex items-center gap-2 text-sm font-semibold text-textPrimary">
          <Radio className="w-4 h-4 text-accentEmerald" />
          <span>Режим сети</span>
        </div>

        <div className="grid grid-cols-2 gap-3">
          <div className="rounded-xl bg-accentEmeraldContainer border border-accentEmeraldRing/70 p-3.5">
            <div className="flex items-center justify-between">
              <span className="text-sm font-semibold text-accentEmerald">
                Системный прокси
              </span>
              <span className="w-2 h-2 rounded-full bg-accentEmerald" />
            </div>
            <p className="text-xs text-textSecondary mt-1">
              Активен на Этапе 1 (SOCKS5 + HTTP на 127.0.0.1)
            </p>
          </div>
          <div className="rounded-xl bg-surfaceElevated/50 border border-borderSubtle p-3.5 opacity-65">
            <div className="flex items-center justify-between">
              <span className="text-sm font-medium text-textPrimary">
                TUN + AmneziaWG
              </span>
              <span className="rounded-full bg-surfaceCard border border-borderSubtle px-2 py-0.5 text-[10px] text-warningAmber">
                Скоро
              </span>
            </div>
            <p className="text-xs text-textSecondary mt-1">
              Системный драйвер Wintun / TUN появится на Этапе 2
            </p>
          </div>
        </div>

        <div className="flex items-center justify-between pt-1 border-t border-dividerHairline">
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
      </section>

      {/* Local proxy & routing */}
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
          <span className="flex items-center gap-1">
            <Shield className="w-3.5 h-3.5 text-accentEmerald" />
            Общее ядро
          </span>
          <span className="text-textPrimary font-mono">
            rust-core + vela-tun-core
          </span>
        </div>
      </section>
    </div>
  );
};
