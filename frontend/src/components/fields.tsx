"use client";

import { FieldError, Input, Label, TextArea, TextField } from "@heroui/react";

export const required = (max: number) => (value: string) =>
  !value.trim()
    ? "Campo obrigatório."
    : value.length > max
      ? `Use no máximo ${max} caracteres.`
      : null;

/** Campo de texto com rótulo e erro (local ou do servidor, via validationErrors do Form). */
export function TextInput({
  name,
  label,
  value,
  onChange,
  validate,
  multiline = false,
  inputMode,
}: {
  name: string;
  label: string;
  value: string;
  onChange: (value: string) => void;
  validate?: (value: string) => string | null;
  multiline?: boolean;
  inputMode?: "decimal";
}) {
  return (
    <div data-field={name}>
      <TextField
        name={name}
        isRequired
        value={value}
        onChange={onChange}
        validate={validate}
        fullWidth
      >
        <Label>{label}</Label>
        {multiline ? <TextArea rows={4} /> : <Input inputMode={inputMode} />}
        <FieldError />
      </TextField>
    </div>
  );
}
