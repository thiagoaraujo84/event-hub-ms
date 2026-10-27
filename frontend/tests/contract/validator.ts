// Valida respostas contra contracts/http/core.openapi.yaml (research R6, SC-004).
// Usado no teste de contrato do dublê e no T33 integrado contra o Núcleo real.
import Ajv2020 from "ajv/dist/2020";
import addFormats from "ajv-formats";
import { readFileSync } from "node:fs";
import { resolve } from "node:path";
import { parse } from "yaml";

// De frontend/tests/contract/ até a raiz do repositório.
export const CONTRACT_PATH = resolve(__dirname, "../../../contracts/http/core.openapi.yaml");

type Json = Record<string, unknown>;
interface Operation {
  responses: Record<string, Json>;
}

export const contract = parse(readFileSync(CONTRACT_PATH, "utf8")) as {
  paths: Record<string, Record<string, Operation>>;
  components: Json;
};

const ajv = new Ajv2020({ strict: false, allErrors: true });
addFormats(ajv);
ajv.addSchema({ $id: "core", components: contract.components });

const ref = (pointer: string) => pointer.replace(/^#/, "core#");

function deref(node: Json): Json {
  if (typeof node.$ref !== "string") return node;
  const parts = node.$ref.replace(/^#\//, "").split("/");
  let target: unknown = contract;
  for (const p of parts) target = (target as Json)[p];
  return target as Json;
}

/** Encontra o caminho do contrato que corresponde a um caminho concreto (sem /api). */
export function matchPath(concrete: string): string | undefined {
  return Object.keys(contract.paths).find((template) =>
    new RegExp(`^${template.replace(/\{\w+\}/g, "[^/]+")}$`).test(concrete),
  );
}

export function hasOperation(method: string, template: string): boolean {
  return Boolean(contract.paths[template]?.[method.toLowerCase()]);
}

/**
 * Lança se o status não for declarado para a operação ou se o corpo não seguir o schema.
 * `template` é o caminho do contrato (ex. "/events/{eventId}"), sem o prefixo /api.
 */
export function validateResponse(
  method: string,
  template: string,
  status: number,
  body: unknown,
): void {
  const operation = contract.paths[template]?.[method.toLowerCase()];
  if (!operation) throw new Error(`${method.toUpperCase()} ${template} não existe no contrato`);
  const declared = operation.responses[String(status)];
  if (!declared)
    throw new Error(`${method.toUpperCase()} ${template} não declara o status ${status}`);
  const content = deref(declared).content as Record<string, { schema: Json }> | undefined;
  if (!content) return;
  const media = content["application/json"] ?? content["application/problem+json"];
  const schema = JSON.parse(JSON.stringify(media.schema), (key, value) =>
    key === "$ref" && typeof value === "string" ? ref(value) : value,
  );
  const validate = ajv.compile(schema);
  if (!validate(body))
    throw new Error(
      `${method.toUpperCase()} ${template} ${status}: ${ajv.errorsText(validate.errors)}\n${JSON.stringify(body)}`,
    );
}
