"use client";

import { FieldError, Input, Label, TextArea, TextField } from "@heroui/react";

export const required = (max: number) => (value: string) =>
  !value.trim()
    ? "Campo obrigatório."
    : value.length > max
      ? `Use no máximo ${max} caracteres.`
      : null;

/**
 * Erro do campo num espaço reservado de uma linha. O erro só some quando o campo perde o foco;
 * clicar em Salvar logo depois de corrigir tira o foco no mousedown. Se a mensagem liberasse
 * espaço, o botão subiria antes do mouseup e o clique se perderia.
 */
export function FieldMessage() {
  return (
    <div className="min-h-4">
      <FieldError />
    </div>
  );
}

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
        <FieldMessage />
      </TextField>
    </div>
  );
}
