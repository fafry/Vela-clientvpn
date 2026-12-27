import React from "react";
import { Home, Server, Terminal, Settings } from "lucide-react";
import type { NavTab } from "../types";

interface NavBarProps {
  active: NavTab;
  onChange: (tab: NavTab) => void;
  connected: boolean;
}

const ITEMS: { id: NavTab; label: string; icon: React.ComponentType<{ className?: string }> }[] = [
  { id: "home", label: "Главная", icon: Home },
  { id: "servers", label: "Серверы", icon: Server },
  { id: "logs", label: "Логи", icon: Terminal },
  { id: "settings", label: "Настройки", icon: Settings },
];

export const NavBar: React.FC<NavBarProps> = ({ active, onChange, connected }) => {
  return (
    <nav className="fixed bottom-4 left-1/2 -translate-x-1/2 z-30 flex items-center gap-1.5 rounded-full bg-surfaceCard/95 backdrop-blur-md border border-borderSubtle px-2.5 py-2 shadow-[0_14px_40px_rgba(0,0,0,0.65)]">
      {ITEMS.map((item) => {
        const Icon = item.icon;
        const isActive = active === item.id;
        return (
          <button
            key={item.id}
            type="button"
            onClick={() => onChange(item.id)}
            className={`relative flex items-center gap-2 rounded-full px-4 py-2 text-sm font-medium transition-all duration-150 ${
              isActive
                ? "bg-accentEmeraldContainer text-accentEmerald border border-accentEmeraldRing/60"
                : "text-textSecondary hover:text-textPrimary hover:bg-surfaceElevated border border-transparent"
            }`}
          >
            <Icon className="w-4 h-4" />
            <span>{item.label}</span>
            {item.id === "home" && connected && (
              <span className="w-1.5 h-1.5 rounded-full bg-accentEmerald shadow-[0_0_8px_#2EE676]" />
            )}
          </button>
        );
      })}
    </nav>
  );
};
