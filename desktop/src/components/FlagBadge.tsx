import React from "react";

interface FlagBadgeProps {
  flagEmoji: string;
  countryCode: string;
  size?: "md" | "sm";
}

export const FlagBadge: React.FC<FlagBadgeProps> = ({
  flagEmoji,
  countryCode,
  size = "md",
}) => {
  const dim = size === "md" ? "w-10 h-10 rounded-[12px] text-lg" : "w-8 h-8 rounded-[10px] text-base";
  const fallback = countryCode && countryCode !== "XX" ? countryCode.toUpperCase() : "🌐";
  const display = flagEmoji && flagEmoji.trim().length > 0 ? flagEmoji : fallback;

  return (
    <div
      className={`${dim} shrink-0 flex items-center justify-center bg-surfaceElevated border border-borderSubtle select-none`}
      title={countryCode || "Server"}
    >
      <span className="leading-none">{display}</span>
    </div>
  );
};
