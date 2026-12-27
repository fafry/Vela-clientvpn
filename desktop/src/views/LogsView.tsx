import React, { useMemo, useState } from "react";
import { Download, Trash2, Check } from "lucide-react";
import type { LogEntry } from "../types";
import { formatLogTime } from "../api";

interface LogsViewProps {
  logs: LogEntry[];
  onClear: () => void;
  onExport: () => Promise<string>;
}

type LogFilter = "all" | "info" | "warning" | "error";

const FILTERS: { id: LogFilter; label: string }[] = [
  { id: "all", label: "Все" },
  { id: "info", label: "INFO" },
  { id: "warning", label: "WARN" },
  { id: "error", label: "ERROR" },
];

export const LogsView: React.FC<LogsViewProps> = ({
  logs,
  onClear,
  onExport,
}) => {
  const [filter, setFilter] = useState<LogFilter>("all");
  const [copied, setCopied] = useState(false);

  const visible = useMemo(
    () =>
      logs.filter((l) => {
        if (filter === "all") return true;
        return l.level === filter;
      }),
    [logs, filter],
  );

  const handleExport = async () => {
    const text = await onExport();
    try {
      await navigator.clipboard.writeText(text);
      setCopied(true);
      window.setTimeout(() => setCopied(false), 1800);
    } catch {
      const blob = new Blob([text], { type: "text/plain;charset=utf-8" });
      const url = URL.createObjectURL(blob);
      const a = document.createElement("a");
      a.href = url;
      a.download = "vela-desktop-logs.txt";
      a.click();
      URL.revokeObjectURL(url);
    }
  };

  return (
    <div className="max-w-4xl mx-auto px-6 pt-5 pb-28 flex flex-col gap-4 h-full">
      <div className="flex items-center justify-between gap-3">
        <div>
          <h1 className="text-xl font-bold text-textPrimary">Логи</h1>
          <p className="text-xs text-textSecondary mt-0.5 tabular-nums">
            События ядра (UUID, ключи и URL скрываются автоматически)
          </p>
        </div>
        <div className="flex items-center gap-2">
          <button
            type="button"
            onClick={handleExport}
            className="flex items-center gap-1.5 rounded-full bg-surfaceCard border border-borderSubtle hover:border-accentEmeraldRing/60 px-3.5 py-1.5 text-xs font-medium text-textPrimary transition"
          >
            {copied ? (
              <>
                <Check className="w-3.5 h-3.5 text-accentEmerald" />
                <span>Скопировано</span>
              </>
            ) : (
              <>
                <Download className="w-3.5 h-3.5 text-accentEmerald" />
                <span>Экспорт</span>
              </>
            )}
          </button>
          <button
            type="button"
            onClick={onClear}
            className="flex items-center gap-1.5 rounded-full bg-dangerCoral/10 border border-dangerCoral/30 hover:bg-dangerCoral/20 px-3.5 py-1.5 text-xs font-medium text-dangerCoral transition"
          >
            <Trash2 className="w-3.5 h-3.5" />
            <span>Очистить</span>
          </button>
        </div>
      </div>

      <div className="flex items-center gap-2">
        {FILTERS.map((f) => (
          <button
            key={f.id}
            type="button"
            onClick={() => setFilter(f.id)}
            className={`rounded-full px-3.5 py-1.5 text-xs font-medium border transition ${
              filter === f.id
                ? "bg-accentEmeraldContainer border-accentEmeraldRing/60 text-accentEmerald"
                : "bg-surfaceCard border-borderSubtle text-textSecondary hover:text-textPrimary"
            }`}
          >
            {f.label}
          </button>
        ))}
      </div>

      <div className="flex-1 min-h-[280px] max-h-[calc(100vh-230px)] overflow-y-auto rounded-2xl bg-surfaceCard border border-borderSubtle p-4 font-mono text-[12px] leading-relaxed select-text">
        {visible.length === 0 ? (
          <p className="text-textSecondary text-center py-8">Нет записей</p>
        ) : (
          <div className="space-y-1">
            {visible.map((entry) => {
              const levelClass =
                entry.level === "error"
                  ? "text-dangerCoral"
                  : entry.level === "warning"
                  ? "text-warningAmber"
                  : "text-textSecondary";
              return (
                <div key={entry.id} className="flex items-start gap-2.5">
                  <span className="text-accentEmerald tabular-nums shrink-0">
                    {formatLogTime(entry.ts)}
                  </span>
                  <span className={`uppercase w-11 shrink-0 ${levelClass}`}>
                    {entry.level === "warning" ? "warn" : entry.level}
                  </span>
                  <span className="text-textSecondary/70 shrink-0">
                    [{entry.source}]
                  </span>
                  <span className="text-textPrimary break-all">
                    {entry.message}
                  </span>
                </div>
              );
            })}
          </div>
        )}
      </div>
    </div>
  );
};
