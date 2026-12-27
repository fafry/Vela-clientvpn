/** @type {import('tailwindcss').Config} */
export default {
  content: ["./index.html", "./src/**/*.{ts,tsx}"],
  theme: {
    extend: {
      colors: {
        bgOled: "#060807",
        surfaceCard: "#0E1210",
        surfaceElevated: "#171D1A",
        borderSubtle: "#1B231E",
        dividerHairline: "#171E1A",
        accentEmerald: "#2EE676",
        accentEmeraldContainer: "#13261B",
        accentEmeraldRing: "#237A47",
        warningAmber: "#E5A93B",
        dangerCoral: "#F06458",
        textPrimary: "#F3F6F4",
        textSecondary: "#849089",
        textOnAccent: "#06110A",
      },
      fontFamily: {
        sans: [
          "Inter",
          "Segoe UI",
          "system-ui",
          "-apple-system",
          "BlinkMacSystemFont",
          "sans-serif",
        ],
        mono: [
          "JetBrains Mono",
          "Cascadia Code",
          "Consolas",
          "ui-monospace",
          "monospace",
        ],
      },
    },
  },
  plugins: [],
};
