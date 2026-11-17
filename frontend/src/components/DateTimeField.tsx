"use client";

import { DateField, Label } from "@heroui/react";
import type { ZonedDateTime } from "@internationalized/date";
import { FieldMessage } from "./fields";
import { fromRfc3339, placeholderNow, toRfc3339 } from "@/lib/datetime";

/**
 * Data e hora no fuso do navegador; o valor trafega como RFC 3339 com offset
 * (contrato). `validate` recebe o valor já em RFC 3339.
 */
export function DateTimeField({
  name,
  label,
  value,
  onChange,
  validate,
}: {
  name: string;
  label: string;
  value: string;
  onChange: (value: string) => void;
  validate?: (value: string) => string | null;
}) {
  return (
    <div data-field={name}>
      <DateField<ZonedDateTime>
        name={name}
        isRequired
        granularity="minute"
        hideTimeZone
        hourCycle={24}
        value={value ? fromRfc3339(value) : null}
        placeholderValue={placeholderNow()}
        onChange={(v) => onChange(v ? toRfc3339(v) : "")}
        validate={(v) => (v ? (validate?.(toRfc3339(v)) ?? null) : "Campo obrigatório.")}
      >
        <Label>{label}</Label>
        <DateField.Group fullWidth>
          <DateField.Input>{(segment) => <DateField.Segment segment={segment} />}</DateField.Input>
        </DateField.Group>
        <FieldMessage />
      </DateField>
    </div>
  );
}
