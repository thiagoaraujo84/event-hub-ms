"use client";

import { useRouter, useSearchParams } from "next/navigation";
import { Suspense } from "react";
import { OrganizerHome } from "@/components/OrganizerHome";

function OrganizerPage() {
  const router = useRouter();
  const organizationId = useSearchParams().get("organizationId");
  return (
    <OrganizerHome
      organizationId={organizationId}
      onSelectOrganization={(id) => router.replace(`/organizer?organizationId=${id}`)}
    />
  );
}

export default function Page() {
  return (
    <Suspense>
      <OrganizerPage />
    </Suspense>
  );
}
