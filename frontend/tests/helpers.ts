// Tokens de teste: JWT sem assinatura válida. A UI e o dublê só leem o payload;
// quem valida a assinatura é o backend (ADR-004, research R4).
const b64url = (obj: object) =>
  Buffer.from(JSON.stringify(obj))
    .toString("base64")
    .replace(/=+$/, "")
    .replace(/\+/g, "-")
    .replace(/\//g, "_");

export function makeToken(
  sub: string,
  roles: string[],
  extra: Record<string, unknown> = {},
): string {
  return [
    b64url({ alg: "none", typ: "JWT" }),
    b64url({ sub, realm_access: { roles }, exp: Math.floor(Date.now() / 1000) + 300, ...extra }),
    "sig",
  ].join(".");
}

export const SEED = {
  participant: "00000000-0000-4000-8000-000000000001",
  participant2: "00000000-0000-4000-8000-000000000005",
  organizer: "00000000-0000-4000-8000-000000000002",
  admin: "00000000-0000-4000-8000-000000000003",
  organization: "10000000-0000-4000-8000-000000000001",
  otherOrganization: "10000000-0000-4000-8000-000000000002",
} as const;

export const organizerToken = () => makeToken(SEED.organizer, ["ORGANIZER"]);
export const participantToken = () => makeToken(SEED.participant, ["PARTICIPANT"]);
export const participant2Token = () => makeToken(SEED.participant2, ["PARTICIPANT"]);
