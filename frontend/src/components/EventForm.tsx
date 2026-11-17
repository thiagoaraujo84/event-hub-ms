"use client";

import { Button, Form } from "@heroui/react";
import { useState, type FormEvent } from "react";
import { ProblemError, type FieldErrors } from "@/api/errors";
import type { Event } from "@/api/types";
import { useApi } from "@/api/use-api";
import { useFormDraft } from "@/lib/form-draft";
import { DateTimeField } from "./DateTimeField";
import { ErrorState } from "./ErrorState";
import { required, TextInput } from "./fields";

const EMPTY = { title: "", description: "", startsAt: "", endsAt: "" };

/** Criação de evento (FR-010). As regras locais só orientam; quem decide é o Núcleo (FR-015, FR-016). */
export function EventForm({
  organizationId,
  draftKey,
  onCreated,
}: {
  organizationId: string;
  draftKey: string;
  onCreated: (event: Event) => void;
}) {
  const api = useApi().core;
  const [values, setValues, clearDraft] = useFormDraft(draftKey, EMPTY);
  const [serverErrors, setServerErrors] = useState<FieldErrors>({});
  const [failure, setFailure] = useState<string | null>(null);
  const [pending, setPending] = useState(false);
  const set = (field: keyof typeof EMPTY) => (value: string) =>
    setValues({ ...values, [field]: value });

  async function submit(e: FormEvent<HTMLFormElement>) {
    e.preventDefault();
    if (pending) return;
    setPending(true);
    setFailure(null);
    try {
      const event = await api.createEvent(organizationId, values);
      clearDraft();
      onCreated(event);
    } catch (error) {
      if (error instanceof ProblemError && Object.keys(error.fieldErrors).length)
        setServerErrors(error.fieldErrors);
      else
        setFailure(
          error instanceof ProblemError && error.detail
            ? error.detail
            : "Não foi possível salvar o evento.",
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
      <TextInput
        name="description"
        label="Descrição pública"
        multiline
        value={values.description}
        onChange={set("description")}
        validate={required(5000)}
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
        validate={(end) =>
          values.startsAt && Date.parse(end) <= Date.parse(values.startsAt)
            ? "O término deve ser posterior ao início."
            : null
        }
      />
      {failure && <ErrorState title="Não salvo" message={failure} />}
      <Button type="submit" isPending={pending} className="mt-2 self-start">
        Salvar
      </Button>
    </Form>
  );
}
