// O contrato usa instantes RFC 3339 com fuso explícito; a interface mostra e coleta
// no fuso do navegador (spec, casos de borda).
import {
  getLocalTimeZone,
  now,
  parseAbsolute,
  toZoned,
  type CalendarDateTime,
  type ZonedDateTime,
} from "@internationalized/date";

/**
 * -> "2026-12-01T09:00:00-03:00" (sem o nome do fuso entre colchetes). Uma data sem fuso
 * é interpretada no fuso do navegador.
 */
export function toRfc3339(value: ZonedDateTime | CalendarDateTime): string {
  const zoned = "timeZone" in value ? value : toZoned(value, getLocalTimeZone());
  return zoned
    .set({ millisecond: 0 })
    .toString()
    .replace(/\[.+\]$/, "");
}

/** Valor inicial dos segmentos do campo: agora, no fuso do navegador, sem segundos. */
export function placeholderNow(): ZonedDateTime {
  return now(getLocalTimeZone()).set({ second: 0, millisecond: 0 });
}

export function fromRfc3339(value: string, timeZone: string = getLocalTimeZone()): ZonedDateTime {
  return parseAbsolute(value, timeZone);
}

const display = new Intl.DateTimeFormat("pt-BR", { dateStyle: "short", timeStyle: "short" });

export function formatDateTime(value: string): string {
  return display.format(new Date(value));
}

export function formatPeriod(start: string, end: string): string {
  return `${formatDateTime(start)} – ${formatDateTime(end)}`;
}
