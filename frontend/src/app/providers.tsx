"use client";

import { useRouter } from "next/navigation";
import { useEffect, useState, type ReactNode } from "react";
import { AuthProvider, useAuth } from "react-oidc-context";
import { oidcConfig, RETURN_TO_KEY } from "@/auth/oidc-config";
import { MockProvider } from "./mock-provider";

/** Depois do callback do login, navega para a página que a pessoa tentou abrir. */
function ReturnTo() {
  const auth = useAuth();
  const router = useRouter();
  useEffect(() => {
    if (!auth.isAuthenticated) return;
    let target: string | null = null;
    try {
      target = sessionStorage.getItem(RETURN_TO_KEY);
      sessionStorage.removeItem(RETURN_TO_KEY);
    } catch {
      target = null;
    }
    if (
      target &&
      target.startsWith("/") &&
      target !== window.location.pathname + window.location.search
    )
      router.replace(target);
  }, [auth.isAuthenticated, router]);
  return null;
}

export function Providers({ children }: { children: ReactNode }) {
  // A aplicação roda só no navegador (ADR-010): a configuração OIDC usa window.
  const [config, setConfig] = useState<ReturnType<typeof oidcConfig> | null>(null);
  // eslint-disable-next-line react-hooks/set-state-in-effect -- inicialização única no cliente
  useEffect(() => setConfig(oidcConfig()), []);
  if (!config) return null;

  return (
    <MockProvider>
      <AuthProvider {...config}>
        <ReturnTo />
        {children}
      </AuthProvider>
    </MockProvider>
  );
}
