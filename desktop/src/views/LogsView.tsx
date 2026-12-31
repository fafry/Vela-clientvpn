import React, { useCallback, useEffect, useMemo, useRef, useState } from "react";
import { Download, Trash2, Check } from "lucide-react";
import type { LogEntry } from "../types";
import { formatLogTime } from "../api";

interface LogsViewProps {
  logs: LogEntry[];
  onClear: () => void;
  onExport: () => Promise<string>;
}

type LogFilter = "all" | "info" | "warning" | "error";

const DEFAULT_VISIBLE = 200;
const VISIBLE_STEP = 200;

const FILTERS: { id: LogFilter; label: string }[] = [
  { id: "all", label: "Все" },
  { id: "info", label: "INFO" },
  { id: "warning", label: "WARN" },
  { id: "error", label: "ERROR" },
];

const LogRow = React.memo<{ entry: LogEntry }>(({ entry }) => {
  const levelClass =
    entry.level === "error"
      ? "text-dangerCoral"
      : entry.level === "warning"
      ? "text-warningAmber"
      : "text-textSecondary";
  return (
    <div className="flex items-start gap-2.5">
      <span className="text-accentEmerald tabular-nums shrink-0">
        {formatLogTime(entry.ts)}
      </span>
      <span className={`uppercase w-11 shrink-0 ${levelClass}`}>
        {entry.level === "warning" ? "warn" : entry.level}
      </span>
      <span className="text-textSecondary/70 shrink-0">[{entry.source}]</span>
      <span className="text-textPrimary break-all">{entry.message}</span>
    </div>
  );
});
LogRow.displayName = "LogRow";

export const LogsView: React.FC<LogsViewProps> = ({
  logs,
  onClear,
  onExport,
}) => {
  const [filter, setFilter] = useState<LogFilter>("all");
  const [visibleLimit, setVisibleLimit] = useState<number>(DEFAULT_VISIBLE);
  const [copied, setCopied] = useState(false);

  const scrollRef = useRef<HTMLDivElement | null>(null);
  const isAtBottomRef = useRef<boolean>(true);
  const rafRef = useRef<number | null>(null);

  const filtered = useMemo(
    () =>
      filter === "all" ? logs : logs.filter((l) => l.level === filter),
    [logs, filter],
  );

  const displayed = useMemo(() => {
    if (filtered.length <= visibleLimit) return filtered;
    return filtered.slice(filtered.length - visibleLimit);
  }, [filtered, visibleLimit]);

  const hiddenCount = Math.max(0, filtered.length - displayed.length);

  const handleScroll = useCallback(() => {
    const el = scrollRef.current;
    if (!el) return;
    isAtBottomRef.current = el.scrollHeight - el.scrollTop - el.clientHeight < 80;
  }, []);

  useEffect(() => {
    if (!isAtBottomRef.current) return;
    if (rafRef.current !== null) cancelAnimationFrame(rafRef.current);
    rafRef.current = requestAnimationFrame(() => {
      const el = scrollRef.current;
      if (el) el.scrollTop = el.scrollHeight;
      rafRef.current = null;
    });
    return () => {
      if (rafRef.current !== null) {
        cancelAnimationFrame(rafRef.current);
        rafRef.current = null;
      }
    };
  }, [displayed]);

  const handleFilterChange = (nextFilter: LogFilter) => {
    setFilter(nextFilter);
    setVisibleLimit(DEFAULT_VISIBLE);
    isAtBottomRef.current = true;
  };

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
      window.setTimeout(() => URL.revokeObjectURL(url), 1000);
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
            className="flex items-center gap-1.5 rounded-full bg-surfaceCard border border-borderSubtle hover:border-accentEmeraldRing/60 px-3.5 py-1.5 text-xs font-medium text-textPrimary transition-colors"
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
            className="flex items-center gap-1.5 rounded-full bg-dangerCoral/10 border border-dangerCoral/30 hover:bg-dangerCoral/20 px-3.5 py-1.5 text-xs font-medium text-dangerCoral transition-colors"
          >
            <Trash2 className="w-3.5 h-3.5" />
            <span>Очистить</span>
          </button>
        </div>
      </div>

      <div className="flex items-center justify-between gap-2 flex-wrap">
        <div className="flex items-center gap-2">
          {FILTERS.map((f) => (
            <button
              key={f.id}
              type="button"
              onClick={() => handleFilterChange(f.id)}
              className={`rounded-full px-3.5 py-1.5 text-xs font-medium border transition-colors ${
                filter === f.id
                  ? "bg-accentEmeraldContainer border-accentEmeraldRing/60 text-accentEmerald"
                  : "bg-surfaceCard border-borderSubtle text-textSecondary hover:text-textPrimary"
              }`}
            >
              {f.label}
            </button>
          ))}
        </div>
        {filtered.length > 0 && (
          <span className="text-[11px] text-textSecondary tabular-nums">
            Показано {displayed.length} из {filtered.length}
          </span>
        )}
      </div>

      <div
        ref={scrollRef}
        onScroll={handleScroll}
        style={{ contain: "layout style paint" }}
        className="flex-1 min-h-[280px] max-h-[calc(100vh-230px)] overflow-y-auto rounded-2xl bg-surfaceCard border border-borderSubtle p-4 font-mono text-[12px] leading-relaxed select-text"
      >
        {displayed.length === 0 ? (
          <p className="text-textSecondary text-center py-8">Нет записей</p>
        ) : (
          <div className="space-y-1">
            {hiddenCount > 0 && (
              <div className="flex items-center justify-center gap-2 pb-3 mb-2 border-b border-dividerHairline">
                <button
                  type="button"
                  onClick={() => {
                    isAtBottomRef.current = false;
                    setVisibleLimit((prev) => prev + VISIBLE_STEP);
                  }}
                  className="rounded-full bg-surfaceElevated border border-borderSubtle hover:border-accentEmeraldRing/60 px-3 py-1 text-[11px] font-sans text-textPrimary transition-colors"
                >
                  Показать ещё {Math.min(VISIBLE_STEP, hiddenCount)}
                </button>
                <button
                  type="button"
                  onClick={() => {
                    isAtBottomRef.current = false;
                    setVisibleLimit(filtered.length);
                  }}
                  className="rounded-full bg-accentEmeraldContainer border border-accentEmeraldRing/60 px-3 py-1 text-[11px] font-sans text-accentEmerald transition-colors"
                >
                  Показать все ({filtered.length})
                </button>
              </div>
            )}
            {displayed.map((entry) => (
              <LogRow key={entry.id} entry={entry} />
            ))}
          </div>
        )}
      </div>
    </div>
  );
};
