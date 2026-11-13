"use client";

// Rascunho de formulário em sessionStorage: se a sessão expirar no meio do preenchimento
// e a pessoa precisar entrar de novo, os dados digitados voltam (spec, casos de borda).
// Guarda só os campos do formulário, nunca token nem perfil (FR-023).
import { useCallback, useState } from "react";

const storageKey = (key: string) => `draft:${key}`;

function load<T extends Record<string, unknown>>(key: string, initial: T): T {
  try {
    const raw = sessionStorage.getItem(storageKey(key));
    if (!raw) return initial;
    const saved = JSON.parse(raw);
    if (!saved || typeof saved !== "object") return initial;
    const merged = { ...initial };
    for (const field of Object.keys(initial) as (keyof T)[]) {
      if (typeof saved[field] === typeof initial[field]) merged[field] = saved[field];
    }
    return merged;
  } catch {
    return initial;
  }
}

export function useFormDraft<T extends Record<string, unknown>>(
  key: string,
  initial: T,
): [T, (values: T) => void, () => void] {
  const [values, setValues] = useState<T>(() => load(key, initial));

  const update = useCallback(
    (next: T) => {
      setValues(next);
      try {
        sessionStorage.setItem(storageKey(key), JSON.stringify(next));
      } catch {
        // Sem storage (modo privado, cota): o formulário continua funcionando sem rascunho.
      }
    },
    [key],
  );

  const clear = useCallback(() => {
    try {
      sessionStorage.removeItem(storageKey(key));
    } catch {
      // idem
    }
  }, [key]);

  return [values, update, clear];
}
