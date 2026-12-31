import React, { useEffect, useState } from "react";
import { X, Eye, EyeOff, Shield } from "lucide-react";
import type { AwgEditParams } from "../types";

interface AwgEditModalProps {
  serverId: string;
  serverName: string;
  onClose: () => void;
  onLoad: (serverId: string) => Promise<AwgEditParams>;
  onRevealKeys: (serverId: string) => Promise<[string, string | null]>;
  onSave: (serverId: string, params: AwgEditParams) => Promise<void>;
}

const numOrNull = (v: string): number | null => {
  const t = v.trim();
  if (!t) return null;
  const n = Number(t);
  return Number.isInteger(n) ? n : null;
};

export const AwgEditModal: React.FC<AwgEditModalProps> = ({
  serverId,
  serverName,
  onClose,
  onLoad,
  onRevealKeys,
  onSave,
}) => {
  const [loading, setLoading] = useState(true);
  const [saving, setSaving] = useState(false);
  const [error, setError] = useState<string | null>(null);
  const [showKeys, setShowKeys] = useState(false);
  const [form, setForm] = useState<AwgEditParams | null>(null);
  const [privInput, setPrivInput] = useState("");
  const [pskInput, setPskInput] = useState("");

  useEffect(() => {
    let active = true;
    setLoading(true);
    setError(null);
    setShowKeys(false);
    setPrivInput("");
    setPskInput("");
    onLoad(serverId)
      .then((p) => {
        if (active) {
          setForm(p);
          setLoading(false);
        }
      })
      .catch((err) => {
        if (active) {
          setError(err instanceof Error ? err.message : String(err));
          setLoading(false);
        }
      });
    return () => {
      active = false;
    };
  }, [serverId, onLoad]);

  const toggleReveal = async () => {
    if (!showKeys) {
      try {
        const [pk, psk] = await onRevealKeys(serverId);
        setPrivInput(pk);
        setPskInput(psk ?? "");
        setShowKeys(true);
      } catch (err) {
        setError(err instanceof Error ? err.message : String(err));
      }
    } else {
      setShowKeys(false);
      setPrivInput("");
      setPskInput("");
    }
  };

  const handleSubmit = async (e: React.FormEvent) => {
    e.preventDefault();
    if (!form) return;
    setSaving(true);
    setError(null);
    try {
      await onSave(serverId, {
        ...form,
        privateKey: showKeys && privInput.trim() ? privInput.trim() : null,
        presharedKey: showKeys ? pskInput.trim() : null,
      });
      onClose();
    } catch (err) {
      setError(err instanceof Error ? err.message : String(err));
    } finally {
      setSaving(false);
    }
  };

  const fieldCls =
    "w-full rounded-xl bg-surfaceElevated border border-borderSubtle px-3 py-1.5 text-xs font-mono text-textPrimary focus:outline-none focus:border-accentEmeraldRing";

  return (
    <div className="fixed inset-0 z-50 flex items-center justify-center bg-black/75 backdrop-blur-sm p-4">
      <div className="w-full max-w-lg max-h-[90vh] overflow-y-auto rounded-2xl bg-surfaceCard border border-borderSubtle p-5 shadow-2xl">
        <div className="flex items-center justify-between mb-4">
          <div className="flex items-center gap-2.5">
            <div className="w-9 h-9 rounded-xl bg-accentEmeraldContainer border border-accentEmeraldRing/50 flex items-center justify-center text-accentEmerald">
              <Shield className="w-4 h-4" />
            </div>
            <div>
              <h2 className="text-sm font-semibold text-textPrimary">
                Параметры WireGuard / AmneziaWG
              </h2>
              <p className="text-[11px] text-textSecondary">{serverName}</p>
            </div>
          </div>
          <button
            type="button"
            onClick={onClose}
            className="w-8 h-8 rounded-full flex items-center justify-center text-textSecondary hover:text-textPrimary hover:bg-surfaceElevated"
          >
            <X className="w-4 h-4" />
          </button>
        </div>

        {loading || !form ? (
          <p className="text-xs text-textSecondary py-6 text-center">
            {error ?? "Загрузка параметров..."}
          </p>
        ) : (
          <form onSubmit={handleSubmit} className="space-y-3">
            <div className="grid grid-cols-3 gap-2.5">
              <div className="col-span-2">
                <label className="block text-[11px] text-textSecondary mb-1">
                  Endpoint (host:port)
                </label>
                <input
                  type="text"
                  required
                  value={form.endpoint}
                  onChange={(e) => setForm({ ...form, endpoint: e.target.value })}
                  className={fieldCls}
                />
              </div>
              <div>
                <label className="block text-[11px] text-textSecondary mb-1">
                  MTU
                </label>
                <input
                  type="number"
                  min={576}
                  max={9000}
                  value={form.mtu ?? ""}
                  placeholder="1420"
                  onChange={(e) =>
                    setForm({ ...form, mtu: numOrNull(e.target.value) })
                  }
                  className={fieldCls}
                />
              </div>
            </div>

            <div className="grid grid-cols-3 gap-2.5">
              <div>
                <label className="block text-[11px] text-textSecondary mb-1">
                  Keepalive (с)
                </label>
                <input
                  type="number"
                  min={0}
                  max={65535}
                  value={form.keepalive ?? ""}
                  placeholder="25"
                  onChange={(e) =>
                    setForm({ ...form, keepalive: numOrNull(e.target.value) })
                  }
                  className={fieldCls}
                />
              </div>
              <div className="col-span-2">
                <label className="block text-[11px] text-textSecondary mb-1">
                  DNS (через запятую)
                </label>
                <input
                  type="text"
                  value={form.dns}
                  placeholder="1.1.1.1, 8.8.8.8"
                  onChange={(e) => setForm({ ...form, dns: e.target.value })}
                  className={fieldCls}
                />
              </div>
            </div>

            <div className="pt-2 border-t border-dividerHairline">
              <p className="text-[11px] uppercase tracking-wider text-textSecondary mb-2">
                Обфускация AmneziaWG
              </p>
              <div className="grid grid-cols-5 gap-2">
                {(
                  [
                    ["jc", "Jc"],
                    ["jmin", "Jmin"],
                    ["jmax", "Jmax"],
                    ["s1", "S1"],
                    ["s2", "S2"],
                  ] as const
                ).map(([k, label]) => (
                  <div key={k}>
                    <label className="block text-[10px] text-textSecondary mb-1">
                      {label}
                    </label>
                    <input
                      type="number"
                      value={form[k] ?? ""}
                      onChange={(e) =>
                        setForm({ ...form, [k]: numOrNull(e.target.value) })
                      }
                      className={fieldCls}
                    />
                  </div>
                ))}
              </div>
              <div className="grid grid-cols-4 gap-2 mt-2">
                {(
                  [
                    ["h1", "H1"],
                    ["h2", "H2"],
                    ["h3", "H3"],
                    ["h4", "H4"],
                  ] as const
                ).map(([k, label]) => (
                  <div key={k}>
                    <label className="block text-[10px] text-textSecondary mb-1">
                      {label}
                    </label>
                    <input
                      type="number"
                      value={form[k] ?? ""}
                      onChange={(e) =>
                        setForm({ ...form, [k]: numOrNull(e.target.value) })
                      }
                      className={fieldCls}
                    />
                  </div>
                ))}
              </div>
            </div>

            <div className="pt-2 border-t border-dividerHairline space-y-2">
              <div className="flex items-center justify-between">
                <span className="text-[11px] uppercase tracking-wider text-textSecondary">
                  Ключи (скрыты по умолчанию)
                </span>
                <button
                  type="button"
                  onClick={toggleReveal}
                  className="flex items-center gap-1 text-xs text-accentEmerald hover:underline"
                >
                  {showKeys ? (
                    <>
                      <EyeOff className="w-3.5 h-3.5" />
                      <span>Скрыть</span>
                    </>
                  ) : (
                    <>
                      <Eye className="w-3.5 h-3.5" />
                      <span>Показать</span>
                    </>
                  )}
                </button>
              </div>
              {showKeys ? (
                <div className="space-y-2">
                  <div>
                    <label className="block text-[10px] text-textSecondary mb-1">
                      PrivateKey
                    </label>
                    <input
                      type="text"
                      value={privInput}
                      onChange={(e) => setPrivInput(e.target.value)}
                      className={fieldCls}
                    />
                  </div>
                  <div>
                    <label className="block text-[10px] text-textSecondary mb-1">
                      PresharedKey (опционально)
                    </label>
                    <input
                      type="text"
                      value={pskInput}
                      onChange={(e) => setPskInput(e.target.value)}
                      className={fieldCls}
                    />
                  </div>
                </div>
              ) : (
                <p className="text-[11px] text-textSecondary">
                  PrivateKey: {form.hasPrivateKey ? "••••••••••••" : "нет"} ·
                  PresharedKey: {form.hasPresharedKey ? "••••••••••••" : "нет"}
                </p>
              )}
            </div>

            {error && (
              <div className="rounded-xl bg-dangerCoral/10 border border-dangerCoral/30 px-3 py-2 text-xs text-dangerCoral">
                {error}
              </div>
            )}

            <div className="flex items-center justify-end gap-2 pt-2">
              <button
                type="button"
                onClick={onClose}
                className="rounded-full px-4 py-2 text-sm text-textSecondary hover:text-textPrimary hover:bg-surfaceElevated"
              >
                Отмена
              </button>
              <button
                type="submit"
                disabled={saving}
                className="rounded-full bg-accentEmerald text-textOnAccent font-semibold px-5 py-2 text-sm disabled:opacity-50"
              >
                {saving ? "Сохранение..." : "Сохранить"}
              </button>
            </div>
          </form>
        )}
      </div>
    </div>
  );
};
