import type { NextConfig } from "next";
import { PHASE_DEVELOPMENT_SERVER } from "next/constants";

// Exportação estática (ADR-010, research R2): sem servidor Node em produção,
// então NextAuth, BFF e Route Handlers ficam impossíveis por construção.
export default function config(phase: string): NextConfig {
  return {
    output: "export",
    trailingSlash: false,
    images: { unoptimized: true },
    turbopack: {
      rules: {
        "*.css": {
          loaders: ["@tailwindcss/turbopack"],
          as: "*.css",
        },
      },
      // Fora do `next dev`, o worker do dublê é trocado por um stub: o MSW não entra
      // no grafo do build (FR-020), o que `npm run check:no-mock` confere.
      ...(phase !== PHASE_DEVELOPMENT_SERVER && {
        resolveAlias: { "@mocks/browser": "./mocks/browser.disabled.ts" },
      }),
    },
  };
}
