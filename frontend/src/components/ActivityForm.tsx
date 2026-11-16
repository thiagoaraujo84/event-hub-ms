"use client";

import { Button, Form, Label, NumberField, Switch } from "@heroui/react";
import { useState, type FormEvent } from "react";
import { ProblemError, type FieldErrors } from "@/api/errors";
import type { Activity } from "@/api/types";
import { useApi } from "@/api/use-api";
import { useFormDraft } from "@/lib/form-draft";
import { parsePrice } from "@/lib/price";
import { DateTimeField } from "./DateTimeField";
import { ErrorState } from "./ErrorState";
import { FieldMessage, required, TextInput } from "./fields";

const EMPTY = {
  title: "",
  startsAt: "",
  endsAt: "",
  price: "",
  capacity: NaN,
  registrationOpensAt: "",
  registrationClosesAt: "",
  waitlistEnabled: false,
};

type Values = typeof EMPTY;

const after = (start: string, message: string) => (end: string) =>
  start && Date.parse(end) <= Date.parse(start) ? message : null;

/** Criação de atividade (FR-013). Preço "0" = gratuita; a decisão final é do Núcleo (FR-015, FR-016). */
export function ActivityForm({
  eventId,
  draftKey,
  onCreated,
}: {
  eventId: string;
  draftKey: string;
  onCreated: (activity: Activity) => void;
}) {
  const api = useApi().core;
  const [values, setValues, clearDraft] = useFormDraft<Values>(draftKey, EMPTY);
  const [serverErrors, setServerErrors] = useState<FieldErrors>({});
  const [failure, setFailure] = useState<string | null>(null);
  const [pending, setPending] = useState(false);
  const set =
    <K extends keyof Values>(field: K) =>
    (value: Values[K]) =>
      setValues({ ...values, [field]: value });

  async function submit(e: FormEvent<HTMLFormElement>) {
    e.preventDefault();
    const price = parsePrice(values.price);
    if (pending || price === null) return;
    setPending(true);
    setFailure(null);
    try {
      const activity = await api.createActivity(eventId, { ...values, price });
      clearDraft();
      onCreated(activity);
    } catch (error) {
      if (error instanceof ProblemError && Object.keys(error.fieldErrors).length)
        setServerErrors(error.fieldErrors);
      else
        setFailure(
          error instanceof ProblemError && error.detail
            ? error.detail
            : "Não foi possível salvar a atividade.",
        );
    } finally {
      setPending(false);
    }
  }

  return (
    <Form
      className="flex max-w-xl flex-col gap-2"
      validationErrors={serverErrors}
      onSubmit={submit}
    >
      <TextInput
        name="title"
        label="Título"
        value={values.title}
        onChange={set("title")}
        validate={required(200)}
      />
      <DateTimeField
        name="startsAt"
        label="Início"
        value={values.startsAt}
        onChange={set("startsAt")}
      />
      <DateTimeField
        name="endsAt"
        label="Término"
        value={values.endsAt}
        onChange={set("endsAt")}
        validate={after(values.startsAt, "O término deve ser posterior ao início.")}
      />
      <TextInput
        name="price"
        label="Preço (R$)"
        inputMode="decimal"
        value={values.price}
        onChange={set("price")}
        validate={(v) =>
          parsePrice(v) === null ? "Informe um preço maior ou igual a zero." : null
        }
      />
      <div data-field="capacity">
        <NumberField
          name="capacity"
          isRequired
          value={values.capacity}
          onChange={set("capacity")}
          formatOptions={{ maximumFractionDigits: 0 }}
          validate={(v) =>
            Number.isInteger(v) && v >= 1 ? null : "A capacidade deve ser no mínimo 1."
          }
        >
          <Label>Capacidade</Label>
          <NumberField.Group>
            <NumberField.DecrementButton />
            <NumberField.Input />
            <NumberField.IncrementButton />
          </NumberField.Group>
          <FieldMessage />
        </NumberField>
      </div>
      <DateTimeField
        name="registrationOpensAt"
        label="Abertura das inscrições"
        value={values.registrationOpensAt}
        onChange={set("registrationOpensAt")}
      />
      <DateTimeField
        name="registrationClosesAt"
        label="Encerramento das inscrições"
        value={values.registrationClosesAt}
        onChange={set("registrationClosesAt")}
        validate={(v) =>
          after(
            values.registrationOpensAt,
            "O encerramento das inscrições deve ser posterior à abertura.",
          )(v) ??
          (values.startsAt && Date.parse(v) > Date.parse(values.startsAt)
            ? "As inscrições devem encerrar até o início da atividade."
            : null)
        }
      />
      <div data-field="waitlistEnabled">
        <Switch isSelected={values.waitlistEnabled} onChange={set("waitlistEnabled")}>
          <Switch.Content>
            <Switch.Control>
              <Switch.Thumb />
            </Switch.Control>
            Lista de espera
          </Switch.Content>
        </Switch>
      </div>
      {failure && <ErrorState title="Não salvo" message={failure} />}
      <Button type="submit" isPending={pending} className="mt-2 self-start">
        Salvar
      </Button>
    </Form>
  );
}
