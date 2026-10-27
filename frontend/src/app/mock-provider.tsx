"use client";

import { useEffect, useState, type ReactNode } from "react";

// Dublê do Núcleo (research R6): só em `next dev`, com NEXT_PUBLIC_API_MOCKING=enabled.
// Fora do `next dev`, `@mocks/browser` aponta para um stub (next.config.ts), então o
// MSW não entra no build da imagem; `npm run check:no-mock` confirma (FR-020).
function MswGate({ children }: { children: ReactNode }) {
  const [ready, setReady] = useState(false);

  useEffect(() => {
    import("@mocks/browser")
      .then(({ worker }) => worker.start({ onUnhandledRequest: "bypass", quiet: true }))
      .then(() => setReady(true));
  }, []);

  return ready ? children : null;
}

function Passthrough({ children }: { children: ReactNode }) {
  return children;
}

export const MockProvider =
  process.env.NEXT_PUBLIC_API_MOCKING === "enabled" ? MswGate : Passthrough;
