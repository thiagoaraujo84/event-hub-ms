"use client";

import { Accordion } from "@heroui/react";
import type { ReactNode } from "react";

/** Seção "Encerradas", recolhida por padrão (FR-001a, S13 research R7). */
export function EndedSection({ count, children }: { count: number; children: ReactNode }) {
  if (count === 0) return null;
  return (
    <Accordion>
      <Accordion.Item id="ended">
        <Accordion.Heading>
          <Accordion.Trigger>
            Encerradas ({count})
            <Accordion.Indicator />
          </Accordion.Trigger>
        </Accordion.Heading>
        <Accordion.Panel>
          <Accordion.Body>{children}</Accordion.Body>
        </Accordion.Panel>
      </Accordion.Item>
    </Accordion>
  );
}
