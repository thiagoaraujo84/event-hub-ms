"use client";

// Consulta periódica (S14 research R4, FR-009): só enquanto houver pendência na tela e a aba estiver
// visível; o próximo ciclo só começa depois que o anterior termina, e tudo para ao desmontar.
import { useEffect, useRef, useState } from "react";

export const POLL_INTERVAL_MS = 3_000;

export function usePolling(
  refresh: () => Promise<void>,
  active: boolean,
  intervalMs = POLL_INTERVAL_MS,
): { failures: number } {
  const [failures, setFailures] = useState(0);
  const refreshRef = useRef(refresh);
  useEffect(() => {
    refreshRef.current = refresh;
  });

  useEffect(() => {
    if (!active) return;
    let stopped = false;
    let running = false;
    let timer: ReturnType<typeof setTimeout> | undefined;

    const schedule = () => {
      clearTimeout(timer);
      if (!stopped && document.visibilityState === "visible")
        timer = setTimeout(() => void cycle(), intervalMs);
    };

    async function cycle() {
      if (stopped || running || document.visibilityState !== "visible") return;
      running = true;
      try {
        await refreshRef.current();
        if (!stopped) setFailures(0);
      } catch {
        if (!stopped) setFailures((n) => n + 1);
      } finally {
        running = false;
        schedule();
      }
    }

    const onVisibility = () => {
      if (document.visibilityState === "visible") void cycle();
      else clearTimeout(timer);
    };

    document.addEventListener("visibilitychange", onVisibility);
    schedule();
    return () => {
      stopped = true;
      clearTimeout(timer);
      document.removeEventListener("visibilitychange", onVisibility);
    };
  }, [active, intervalMs]);

  return { failures };
}
