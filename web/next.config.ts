import type { NextConfig } from "next";

const nextConfig: NextConfig = {
  poweredByHeader: false,
  // The badge would cover the account menu on the left, and toasts on the right.
  devIndicators: process.env.DOSERUNNER_DEMO ? false : { position: "bottom-right" },
  turbopack: { root: import.meta.dirname },
  // Otherwise `next dev` keeps writing an AGENTS.md here.
  agentRules: false,
  experimental: { agentUpgrade: false },
  async headers() {
    return [
      {
        source: "/:path*",
        headers: [
          { key: "X-Content-Type-Options", value: "nosniff" },
          { key: "X-Frame-Options", value: "DENY" },
          { key: "Referrer-Policy", value: "same-origin" },
        ],
      },
    ];
  },
};

export default nextConfig;
