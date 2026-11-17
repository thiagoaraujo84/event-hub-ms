// Papéis do access token (`realm_access.roles`, ADR-004). A assinatura NÃO é verificada:
// a checagem na UI só evita oferecer o que o backend vai recusar (research R4).
export type Role = "PARTICIPANT" | "ORGANIZER" | "ADMIN";

function decodePayload(token: string): Record<string, unknown> | null {
  const part = token.split(".")[1];
  if (!part) return null;
  try {
    const base64 = part
      .replace(/-/g, "+")
      .replace(/_/g, "/")
      .padEnd(Math.ceil(part.length / 4) * 4, "=");
    const bytes = Uint8Array.from(atob(base64), (c) => c.charCodeAt(0));
    return JSON.parse(new TextDecoder().decode(bytes));
  } catch {
    return null;
  }
}

export function getRoles(accessToken: string | undefined): string[] {
  if (!accessToken) return [];
  const roles = (decodePayload(accessToken)?.realm_access as { roles?: unknown } | undefined)
    ?.roles;
  return Array.isArray(roles) ? roles.filter((r): r is string => typeof r === "string") : [];
}

export const hasRole = (accessToken: string | undefined, role: Role) =>
  getRoles(accessToken).includes(role);
