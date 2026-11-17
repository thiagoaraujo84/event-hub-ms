"use client";

import { RequireRole } from "@/auth/require-role";
import { MyRegistrations } from "@/components/MyRegistrations";

/** "Minhas inscrições": só com o papel PARTICIPANT (FR-014); o backend filtra pelo sub. */
export default function Page() {
  return (
    <RequireRole role="PARTICIPANT">
      <MyRegistrations />
    </RequireRole>
  );
}
