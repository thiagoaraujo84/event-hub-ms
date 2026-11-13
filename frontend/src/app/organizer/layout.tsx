"use client";

import type { ReactNode } from "react";
import { RequireRole } from "@/auth/require-role";

export default function OrganizerLayout({ children }: { children: ReactNode }) {
  return <RequireRole role="ORGANIZER">{children}</RequireRole>;
}
