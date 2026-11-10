// Estado em memória do dublê do Núcleo (research R6). O seed usa os mesmos ids
// do realm (R10), para que o organizador de seed tenha uma organização.
import type { Activity, Event, Organization } from "../src/api/types";

export const SEED_IDS = {
  organizer: "00000000-0000-4000-8000-000000000002",
  organization: "10000000-0000-4000-8000-000000000001",
  otherOrganization: "10000000-0000-4000-8000-000000000002",
} as const;

interface Db {
  organizations: Organization[];
  members: { organizationId: string; userId: string }[];
  events: Event[];
  activities: Activity[];
}

function seed(): Db {
  return {
    organizations: [
      { organizationId: SEED_IDS.organization, name: "Organização Demo" },
      { organizationId: SEED_IDS.otherOrganization, name: "Outra Organização" },
    ],
    members: [{ organizationId: SEED_IDS.organization, userId: SEED_IDS.organizer }],
    events: [],
    activities: [],
  };
}

export let db: Db = seed();

export function resetDb() {
  db = seed();
}

export const isMember = (organizationId: string, userId: string) =>
  db.members.some((m) => m.organizationId === organizationId && m.userId === userId);
