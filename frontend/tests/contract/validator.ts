// Valida respostas contra os contratos HTTP usados pela UI (S12 research R6, S13 research R1/R11,
// S14 research R1/R7): core.openapi.yaml (Núcleo), registrations.openapi.yaml (Inscrições) e
// payments.openapi.yaml (Pagamentos).
// Usado nos testes de contrato do dublê e nos E2E integrados contra os serviços reais.
import Ajv2020 from "ajv/dist/2020";
import addFormats from "ajv-formats";
import { readFileSync } from "node:fs";
import { resolve } from "node:path";
import { parse } from "yaml";

export type ContractName = "core" | "registrations" | "payments";

type Json = Record<string, unknown>;
interface Operation {
  responses: Record<string, Json>;
}
interface Contract {
  paths: Record<string, Record<string, Operation>>;
  components: Json;
}

// De frontend/tests/contract/ até a raiz do repositório.
const path = (name: ContractName) =>
  resolve(__dirname, `../../../contracts/http/${name}.openapi.yaml`);
export const CONTRACT_PATH = path("core");

export const contracts: Record<ContractName, Contract> = {
  core: parse(readFileSync(path("core"), "utf8")) as Contract,
  registrations: parse(readFileSync(path("registrations"), "utf8")) as Contract,
  payments: parse(readFileSync(path("payments"), "utf8")) as Contract,
};
/** Contrato do Núcleo (mantido para os testes da S12). */
export const contract = contracts.core;

const ajv = new Ajv2020({ strict: false, allErrors: true });
addFormats(ajv);
for (const name of Object.keys(contracts) as ContractName[])
  ajv.addSchema({ $id: name, components: contracts[name].components });

function deref(node: Json, name: ContractName): Json {
  if (typeof node.$ref !== "string") return node;
  let target: unknown = contracts[name];
  for (const p of node.$ref.replace(/^#\//, "").split("/")) target = (target as Json)[p];
  return target as Json;
}

/**
 * Mesmo roteamento do Gateway: o pagamento da inscrição e o webhook são de Pagamentos, testados antes
 * de Inscrições (research R14 da S4); a disponibilidade e o resto de /registrations são de Inscrições.
 */
export function contractFor(concrete: string): ContractName {
  if (/^\/registrations\/[^/]+\/payment$/.test(concrete) || /^\/webhooks\/asaas$/.test(concrete))
    return "payments";
  return /^\/registrations(\/|$)/.test(concrete) ||
    /^\/activities\/[^/]+\/availability$/.test(concrete)
    ? "registrations"
    : "core";
}

const toRegex = (template: string) => new RegExp(`^${template.replace(/\{\w+\}/g, "[^/]+")}$`);

/** Encontra o contrato e o caminho que correspondem a um caminho concreto (sem /api). */
export function matchPath(
  concrete: string,
): { contract: ContractName; template: string } | undefined {
  const name = contractFor(concrete);
  const template = Object.keys(contracts[name].paths).find((t) => toRegex(t).test(concrete));
  return template ? { contract: name, template } : undefined;
}

export function hasOperation(
  method: string,
  template: string,
  name: ContractName = "core",
): boolean {
  return Boolean(contracts[name].paths[template]?.[method.toLowerCase()]);
}

/**
 * Só o status: para respostas cujo corpo o navegador já descartou (a página navegou antes de o
 * teste lê-lo). Lança se a operação não existir ou se o status não for declarado.
 */
export function validateStatus(
  method: string,
  template: string,
  status: number,
  name: ContractName = "core",
): void {
  const operation = contracts[name].paths[template]?.[method.toLowerCase()];
  if (!operation)
    throw new Error(`${method.toUpperCase()} ${template} não existe no contrato ${name}`);
  if (!operation.responses[String(status)])
    throw new Error(`${method.toUpperCase()} ${template} não declara o status ${status}`);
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
  name: ContractName = "core",
): void {
  const operation = contracts[name].paths[template]?.[method.toLowerCase()];
  if (!operation)
    throw new Error(`${method.toUpperCase()} ${template} não existe no contrato ${name}`);
  const declared = operation.responses[String(status)];
  if (!declared)
    throw new Error(`${method.toUpperCase()} ${template} não declara o status ${status}`);
  const content = deref(declared, name).content as Record<string, { schema: Json }> | undefined;
  if (!content) return;
  const media = content["application/json"] ?? content["application/problem+json"];
  const schema = JSON.parse(JSON.stringify(media.schema), (key, value) =>
    key === "$ref" && typeof value === "string" ? value.replace(/^#/, `${name}#`) : value,
  );
  const validate = ajv.compile(schema);
  if (!validate(body))
    throw new Error(
      `${method.toUpperCase()} ${template} ${status}: ${ajv.errorsText(validate.errors)}\n${JSON.stringify(body)}`,
    );
}
