"use client";

import type { ReactNode } from "react";
import { useAuth } from "react-oidc-context";
import { AccessDenied } from "@/components/AccessDenied";
import { RequireAuth } from "./require-auth";
import { hasRole, type Role } from "./roles";

/** Exige sessão e o papel; sem o papel, nada dos filhos é renderizado nem chamado (FR-006). */
export function RequireRole({ role, children }: { role: Role; children: ReactNode }) {
  return (
    <RequireAuth>
      <RoleGate role={role}>{children}</RoleGate>
    </RequireAuth>
  );
}

function RoleGate({ role, children }: { role: Role; children: ReactNode }) {
  const auth = useAuth();
  return hasRole(auth.user?.access_token, role) ? children : <AccessDenied />;
}
