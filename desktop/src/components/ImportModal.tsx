import React, { useState } from "react";
import { X, Link as LinkIcon, Clipboard, FileUp } from "lucide-react";

export type ImportMode = "url" | "raw" | "file";

interface ImportModalProps {
  mode: ImportMode;
  busy: boolean;
  onClose: () => void;
  onImportUrl: (url: string, name?: string) => Promise<void>;
  onImportRaw: (text: string, label?: string) => Promise<void>;
}

export const ImportModal: React.FC<ImportModalProps> = ({
  mode,
  busy,
  onClose,
  onImportUrl,
  onImportRaw,
}) => {
  const [url, setUrl] = useState("");
  const [name, setName] = useState("");
  const [rawText, setRawText] = useState("");
  const [fileName, setFileName] = useState("");
  const [error, setError] = useState<string | null>(null);

  const handleSubmit = async (e: React.FormEvent) => {
    e.preventDefault();
    setError(null);
    try {
      if (mode === "url") {
        await onImportUrl(url, name || undefined);
      } else {
        await onImportRaw(rawText, fileName || name || undefined);
      }
      onClose();
    } catch (err) {
      setError(err instanceof Error ? err.message : String(err));
    }
  };

  const handleFileChange = (e: React.ChangeEvent<HTMLInputElement>) => {
    const file = e.target.files?.[0];
    if (!file) return;
    setFileName(file.name);
    const reader = new FileReader();
    reader.onload = () => {
      setRawText(typeof reader.result === "string" ? reader.result : "");
    };
    reader.readAsText(file);
  };

  const pasteClipboard = async () => {
    try {
      const text = await navigator.clipboard.readText();
      if (mode === "url") setUrl(text.trim());
      else setRawText(text);
    } catch {
      setError("Не удалось прочитать буфер обмена — вставьте текст вручную");
    }
  };

  const title =
    mode === "url"
      ? "Добавить подписку"
      : mode === "file"
      ? "Импорт .conf / JSON"
      : "Вставить ключ или список";

  const Icon = mode === "url" ? LinkIcon : mode === "file" ? FileUp : Clipboard;

  return (
    <div className="fixed inset-0 z-50 flex items-center justify-center bg-black/75 backdrop-blur-sm p-4">
      <div className="w-full max-w-md rounded-2xl bg-surfaceCard border border-borderSubtle p-5 shadow-2xl">
        <div className="flex items-center justify-between mb-4">
          <div className="flex items-center gap-2.5">
            <div className="w-9 h-9 rounded-xl bg-accentEmeraldContainer border border-accentEmeraldRing/50 flex items-center justify-center text-accentEmerald">
              <Icon className="w-4 h-4" />
            </div>
            <h2 className="text-base font-semibold text-textPrimary">{title}</h2>
          </div>
          <button
            type="button"
            onClick={onClose}
            className="w-8 h-8 rounded-full flex items-center justify-center text-textSecondary hover:text-textPrimary hover:bg-surfaceElevated"
          >
            <X className="w-4 h-4" />
          </button>
        </div>

        <form onSubmit={handleSubmit} className="space-y-3">
          <div>
            <label className="block text-xs text-textSecondary mb-1">
              Название (необязательно)
            </label>
            <input
              type="text"
              value={name}
              onChange={(e) => setName(e.target.value)}
              placeholder={mode === "url" ? "Моя подписка" : "Локальный профиль"}
              className="w-full rounded-xl bg-surfaceElevated border border-borderSubtle px-3 py-2 text-sm text-textPrimary placeholder:text-textSecondary/60 focus:outline-none focus:border-accentEmeraldRing"
            />
          </div>

          {mode === "url" ? (
            <div>
              <div className="flex items-center justify-between mb-1">
                <label className="text-xs text-textSecondary">URL подписки</label>
                <button
                  type="button"
                  onClick={pasteClipboard}
                  className="text-xs text-accentEmerald hover:underline"
                >
                  Вставить из буфера
                </button>
              </div>
              <input
                type="url"
                required
                value={url}
                onChange={(e) => setUrl(e.target.value)}
                placeholder="https://example.com/sub/..."
                className="w-full rounded-xl bg-surfaceElevated border border-borderSubtle px-3 py-2 text-sm text-textPrimary placeholder:text-textSecondary/60 focus:outline-none focus:border-accentEmeraldRing"
              />
              <p className="text-[11px] text-textSecondary mt-1">
                URL хранится только локально и не попадает в логи.
              </p>
            </div>
          ) : (
            <div className="space-y-2.5">
              {mode === "file" && (
                <label className="flex items-center justify-center gap-2 rounded-xl border border-dashed border-borderSubtle hover:border-accentEmeraldRing bg-surfaceElevated/60 px-3 py-4 cursor-pointer text-sm text-textSecondary hover:text-textPrimary transition-colors">
                  <FileUp className="w-4 h-4 text-accentEmerald" />
                  <span>{fileName || "Выберите .conf, .json или .txt файл"}</span>
                  <input
                    type="file"
                    accept=".conf,.json,.txt"
                    onChange={handleFileChange}
                    className="hidden"
                  />
                </label>
              )}
              <div>
                <div className="flex items-center justify-between mb-1">
                  <label className="text-xs text-textSecondary">
                    URI (vless/hy2/trojan/vmess/ss/wg/awg), Base64 или .conf
                  </label>
                  <button
                    type="button"
                    onClick={pasteClipboard}
                    className="text-xs text-accentEmerald hover:underline"
                  >
                    Вставить
                  </button>
                </div>
                <textarea
                  required
                  rows={5}
                  value={rawText}
                  onChange={(e) => setRawText(e.target.value)}
                  placeholder="vless://... или содержимое WireGuard .conf"
                  className="w-full rounded-xl bg-surfaceElevated border border-borderSubtle px-3 py-2 text-xs font-mono text-textPrimary placeholder:text-textSecondary/60 focus:outline-none focus:border-accentEmeraldRing resize-none"
                />
              </div>
            </div>
          )}

          {error && (
            <div className="rounded-xl bg-dangerCoral/10 border border-dangerCoral/30 px-3 py-2 text-xs text-dangerCoral">
              {error}
            </div>
          )}

          <div className="flex items-center justify-end gap-2 pt-1">
            <button
              type="button"
              onClick={onClose}
              className="rounded-full px-4 py-2 text-sm text-textSecondary hover:text-textPrimary hover:bg-surfaceElevated"
            >
              Отмена
            </button>
            <button
              type="submit"
              disabled={busy}
              className="rounded-full bg-accentEmerald text-textOnAccent font-semibold px-5 py-2 text-sm hover:brightness-105 disabled:opacity-50 transition"
            >
              {busy ? "Импорт..." : "Импортировать"}
            </button>
          </div>
        </form>
      </div>
    </div>
  );
};
