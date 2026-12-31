import React, { useMemo, useState } from "react";
import {
  Search,
  Star,
  Trash2,
  Activity,
  GitBranch,
  Plus,
  Pencil,
} from "lucide-react";
import type {
  AppSnapshot,
  AwgEditParams,
  DesktopServerView,
} from "../types";
import { latencyColorClass } from "../api";
import { FlagBadge } from "../components/FlagBadge";
import type { ImportMode } from "../components/ImportModal";
import { AwgEditModal } from "../components/AwgEditModal";

interface ServersViewProps {
  snapshot: AppSnapshot;
  pinging: boolean;
  onSelect: (serverId: string) => void;
  onToggleFavorite: (serverId: string) => void;
  onDelete: (serverId: string) => void;
  onPingAll: () => void;
  onSetChain: (serverId: string | null) => void;
  onToggleTechDetails: (value: boolean) => void;
  onOpenImport: (mode: ImportMode) => void;
  onLoadAwg: (serverId: string) => Promise<AwgEditParams>;
  onRevealAwgKeys: (serverId: string) => Promise<[string, string | null]>;
  onSaveAwg: (serverId: string, params: AwgEditParams) => Promise<void>;
}

type FilterChip = "all" | "fav" | "vless" | "wg" | "awg" | "chain";

const CHIPS: { id: FilterChip; label: string }[] = [
  { id: "all", label: "Все" },
  { id: "fav", label: "Избранные" },
  { id: "vless", label: "VLESS" },
  { id: "wg", label: "WG" },
  { id: "awg", label: "AWG" },
  { id: "chain", label: "Цепочки" },
];

export const ServersView: React.FC<ServersViewProps> = ({
  snapshot,
  pinging,
  onSelect,
  onToggleFavorite,
  onDelete,
  onPingAll,
  onSetChain,
  onToggleTechDetails,
  onOpenImport,
  onLoadAwg,
  onRevealAwgKeys,
  onSaveAwg,
}) => {
  const {
    servers,
    subscriptions,
    selectedServerId,
    chainExitServerId,
    settings,
  } = snapshot;
  const [query, setQuery] = useState("");
  const [filter, setFilter] = useState<FilterChip>("all");
  const [editingSrv, setEditingSrv] = useState<DesktopServerView | null>(null);

  const filtered = useMemo(() => {
    const q = query.trim().toLowerCase();
    return servers.filter((s) => {
      if (filter === "fav" && !s.isFavorite) return false;
      if (filter === "vless" && s.protocol !== "vless") return false;
      if (filter === "wg" && !(s.protocol === "wireguard" && !s.isAwg)) return false;
      if (filter === "awg" && !s.isAwg) return false;
      if (filter === "chain" && !s.isChainCapable) return false;
      if (!q) return true;
      return (
        s.name.toLowerCase().includes(q) ||
        s.countryCode.toLowerCase().includes(q) ||
        s.displayProtocol.toLowerCase().includes(q) ||
        (settings.showTechnicalDetails && s.host.toLowerCase().includes(q))
      );
    });
  }, [servers, filter, query, settings.showTechnicalDetails]);

  const grouped = useMemo(() => {
    const map = new Map<
      string,
      { key: string; name: string; servers: DesktopServerView[] }
    >();
    for (const s of filtered) {
      const key = s.subscriptionId ?? "__local__";
      const subName = s.subscriptionId
        ? subscriptions.find((sub) => sub.id === s.subscriptionId)?.name ??
          "Подписка"
        : "Локальные узлы";
      const existing = map.get(key);
      if (existing) {
        existing.servers.push(s);
      } else {
        map.set(key, { key, name: subName, servers: [s] });
      }
    }
    return Array.from(map.values());
  }, [filtered, subscriptions]);

  return (
    <div className="max-w-3xl mx-auto px-6 pt-5 pb-28 flex flex-col gap-4">
      <div className="flex items-center justify-between gap-3">
        <div>
          <h1 className="text-xl font-bold text-textPrimary">Серверы</h1>
          <p className="text-xs text-textSecondary mt-0.5 tabular-nums">
            {filtered.length} из {servers.length}
            {chainExitServerId ? " · активна цепочка" : ""}
          </p>
        </div>
        <div className="flex items-center gap-2">
          <button
            type="button"
            onClick={() => onToggleTechDetails(!settings.showTechnicalDetails)}
            className={`rounded-full px-3 py-1.5 text-xs border transition ${
              settings.showTechnicalDetails
                ? "bg-accentEmeraldContainer border-accentEmeraldRing/60 text-accentEmerald"
                : "bg-surfaceCard border-borderSubtle text-textSecondary hover:text-textPrimary"
            }`}
          >
            Тех. детали
          </button>
          <button
            type="button"
            disabled={servers.length === 0 || pinging}
            onClick={onPingAll}
            className="flex items-center gap-1.5 rounded-full bg-surfaceCard border border-borderSubtle hover:border-accentEmeraldRing/60 px-3 py-1.5 text-xs text-accentEmerald disabled:opacity-40 transition"
          >
            <Activity className={`w-3.5 h-3.5 ${pinging ? "animate-pulse" : ""}`} />
            <span>Пинг</span>
          </button>
          <button
            type="button"
            onClick={() => onOpenImport("url")}
            className="flex items-center justify-center w-8 h-8 rounded-full bg-accentEmeraldContainer border border-accentEmeraldRing/60 text-accentEmerald"
            title="Добавить подписку"
          >
            <Plus className="w-4 h-4" />
          </button>
        </div>
      </div>

      {/* Search pill */}
      <div className="relative">
        <Search className="w-4 h-4 text-textSecondary absolute left-3.5 top-1/2 -translate-y-1/2" />
        <input
          type="text"
          value={query}
          onChange={(e) => setQuery(e.target.value)}
          placeholder="Поиск по названию, стране или протоколу..."
          className="w-full rounded-full bg-surfaceCard border border-borderSubtle pl-10 pr-4 py-2.5 text-sm text-textPrimary placeholder:text-textSecondary/70 focus:outline-none focus:border-accentEmeraldRing"
        />
      </div>

      {/* Filter chips */}
      <div className="flex items-center gap-2 overflow-x-auto pb-1">
        {CHIPS.map((c) => (
          <button
            key={c.id}
            type="button"
            onClick={() => setFilter(c.id)}
            className={`shrink-0 rounded-full px-3.5 py-1.5 text-xs font-medium border transition ${
              filter === c.id
                ? "bg-accentEmeraldContainer border-accentEmeraldRing/60 text-accentEmerald"
                : "bg-surfaceCard border-borderSubtle text-textSecondary hover:text-textPrimary"
            }`}
          >
            {c.label}
          </button>
        ))}
      </div>

      {/* Grouped Server List */}
      {grouped.length === 0 ? (
        <div className="rounded-2xl bg-surfaceCard border border-borderSubtle p-8 text-center">
          <p className="text-sm text-textSecondary">
            {servers.length === 0
              ? "Пока нет серверов. Добавьте подписку или вставьте ключ."
              : "Ничего не найдено по выбранным фильтрам."}
          </p>
        </div>
      ) : (
        <div className="flex flex-col gap-4">
          {grouped.map(({ key, name: groupName, servers: list }) => (
            <section key={key} className="flex flex-col gap-2">
              <h2 className="text-[11px] uppercase tracking-wider text-textSecondary px-1">
                {groupName} · {list.length}
              </h2>
              <div className="rounded-2xl bg-surfaceCard border border-borderSubtle divide-y divide-dividerHairline overflow-hidden">
                {list.map((srv) => {
                  const isSelected = srv.id === selectedServerId;
                  const isChainExit = srv.id === chainExitServerId;
                  const isWg = srv.protocol === "wireguard";
                  return (
                    <div
                      key={srv.id}
                      className={`flex items-center gap-3 px-3.5 py-3 transition ${
                        isSelected
                          ? "bg-accentEmeraldContainer/45"
                          : "hover:bg-surfaceElevated/60"
                      }`}
                    >
                      <button
                        type="button"
                        onClick={() => onSelect(srv.id)}
                        className="flex items-center gap-3 min-w-0 flex-1 text-left"
                      >
                        <FlagBadge
                          flagEmoji={srv.flagEmoji}
                          countryCode={srv.countryCode}
                          size="sm"
                        />
                        <div className="min-w-0 flex-1">
                          <div className="flex items-center gap-2">
                            <span
                              className={`text-sm font-medium truncate ${
                                isSelected
                                  ? "text-accentEmerald"
                                  : "text-textPrimary"
                              }`}
                            >
                              {srv.name}
                            </span>
                            <span className="shrink-0 rounded-full bg-surfaceElevated border border-borderSubtle px-2 py-0.5 text-[10px] text-textSecondary">
                              {srv.displayProtocol}
                            </span>
                            {isChainExit && (
                              <span className="shrink-0 rounded-full bg-accentEmeraldContainer border border-accentEmeraldRing/60 px-2 py-0.5 text-[10px] text-accentEmerald">
                                Выход
                              </span>
                            )}
                          </div>
                          {settings.showTechnicalDetails && (
                            <p className="text-[11px] font-mono text-textSecondary truncate mt-0.5">
                              {srv.host}:{srv.port} ·{" "}
                              {isWg ? "Direct L3" : srv.network}
                              {srv.tlsEnabled ? " · TLS" : ""}
                              {srv.sni ? ` · ${srv.sni}` : ""}
                            </p>
                          )}
                        </div>
                      </button>

                      <span
                        className={`text-xs font-medium tabular-nums w-14 text-right shrink-0 ${latencyColorClass(
                          srv.latencyMs,
                        )}`}
                      >
                        {srv.latencyMs ? `${srv.latencyMs} мс` : "—"}
                      </span>

                      {isWg && (
                        <button
                          type="button"
                          onClick={() => setEditingSrv(srv)}
                          title="Настроить WireGuard / AmneziaWG"
                          className="p-1.5 rounded-full text-textSecondary hover:text-accentEmerald hover:bg-accentEmeraldContainer transition"
                        >
                          <Pencil className="w-3.5 h-3.5" />
                        </button>
                      )}

                      {srv.isChainCapable && !isSelected && (
                        <button
                          type="button"
                          onClick={() => onSetChain(isChainExit ? null : srv.id)}
                          title={
                            isChainExit
                              ? "Убрать из цепочки"
                              : "Использовать как выход цепочки"
                          }
                          className={`p-1.5 rounded-full transition ${
                            isChainExit
                              ? "text-accentEmerald bg-accentEmeraldContainer"
                              : "text-textSecondary hover:text-textPrimary hover:bg-surfaceElevated"
                          }`}
                        >
                          <GitBranch className="w-3.5 h-3.5" />
                        </button>
                      )}

                      <button
                        type="button"
                        onClick={() => onToggleFavorite(srv.id)}
                        className={`p-1.5 rounded-full transition ${
                          srv.isFavorite
                            ? "text-warningAmber"
                            : "text-textSecondary hover:text-textPrimary"
                        }`}
                        title="В избранное"
                      >
                        <Star
                          className="w-3.5 h-3.5"
                          fill={srv.isFavorite ? "currentColor" : "none"}
                        />
                      </button>

                      <button
                        type="button"
                        onClick={() => onDelete(srv.id)}
                        className="p-1.5 rounded-full text-textSecondary hover:text-dangerCoral hover:bg-dangerCoral/10 transition"
                        title="Удалить"
                      >
                        <Trash2 className="w-3.5 h-3.5" />
                      </button>
                    </div>
                  );
                })}
              </div>
            </section>
          ))}
        </div>
      )}

      {editingSrv && (
        <AwgEditModal
          serverId={editingSrv.id}
          serverName={editingSrv.name}
          onClose={() => setEditingSrv(null)}
          onLoad={onLoadAwg}
          onRevealKeys={onRevealAwgKeys}
          onSave={onSaveAwg}
        />
      )}
    </div>
  );
};
