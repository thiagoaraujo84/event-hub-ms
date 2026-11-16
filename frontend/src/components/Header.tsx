"use client";

import { Button } from "@heroui/react";
import Link from "next/link";
import { usePathname, useSearchParams } from "next/navigation";
import { useAuth } from "react-oidc-context";
import { hasRole } from "@/auth/roles";

export function Header() {
  const auth = useAuth();
  const pathname = usePathname();
  const search = useSearchParams().toString();
  const profile = auth.user?.profile;
  // Só a identificação da própria pessoa (FR-023).
  const display = profile?.name ?? profile?.email;

  return (
    <header className="border-b border-default-200">
      <nav className="mx-auto flex w-full max-w-5xl flex-wrap items-center gap-3 px-4 py-3">
        <Link className="text-lg font-semibold" href="/">
          EventHub
        </Link>
        <div className="ml-auto flex flex-wrap items-center gap-3">
          {auth.isAuthenticated ? (
            <>
              {hasRole(auth.user?.access_token, "PARTICIPANT") && (
                <Link className="text-sm underline" href="/registrations">
                  Minhas inscrições
                </Link>
              )}
              {hasRole(auth.user?.access_token, "ORGANIZER") && (
                <Link className="text-sm underline" href="/organizer">
                  Área do organizador
                </Link>
              )}
              {display && <span className="text-sm">{display}</span>}
              <Button size="sm" variant="secondary" onPress={() => auth.signoutRedirect()}>
                Sair
              </Button>
            </>
          ) : (
            <Button
              size="sm"
              onPress={() =>
                auth.signinRedirect({
                  state: { returnTo: search ? `${pathname}?${search}` : pathname },
                })
              }
            >
              Entrar
            </Button>
          )}
        </div>
      </nav>
    </header>
  );
}
