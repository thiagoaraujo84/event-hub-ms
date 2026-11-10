"use client";

import { useCallback, useEffect, useState } from "react";

export type LoadState<T> =
  { status: "loading" } | { status: "error"; error: unknown } | { status: "ready"; data: T };

/** Carrega dados ao montar e quando `deps` mudam; `reload` é o "tentar de novo". */
export function useLoad<T>(load: () => Promise<T>, deps: unknown[]) {
  const [state, setState] = useState<LoadState<T>>({ status: "loading" });
  const [attempt, setAttempt] = useState(0);

  useEffect(() => {
    let active = true;
    // eslint-disable-next-line react-hooks/set-state-in-effect -- reinicia o carregamento
    setState({ status: "loading" });
    load().then(
      (data) => active && setState({ status: "ready", data }),
      (error) => active && setState({ status: "error", error }),
    );
    return () => {
      active = false;
    };
    // eslint-disable-next-line react-hooks/exhaustive-deps -- `deps` é a lista de dependências do chamador
  }, [...deps, attempt]);

  const reload = useCallback(() => setAttempt((n) => n + 1), []);
  return { state, setState, reload };
}
