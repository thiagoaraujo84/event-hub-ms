import { readFileSync } from "node:fs";
import openapiTS, { astToString, COMMENT_HEADER } from "openapi-typescript";

const normalize = (source) => source.replace(/\r\n/g, "\n");
let failed = false;
for (const service of ["core", "reports"]) {
  const contract = new URL(`../../contracts/http/${service}.openapi.yaml`, import.meta.url);
  const schema = new URL(`../src/api/${service}.schema.d.ts`, import.meta.url);
  const generated = `${COMMENT_HEADER}${astToString(await openapiTS(contract))}`;
  if (normalize(generated) !== normalize(readFileSync(schema, "utf8"))) {
    console.error(`Tipos de ${service} desatualizados. Rode npm run gen:types.`);
    failed = true;
  }
}
if (failed) process.exit(1);
console.log("Tipos de Núcleo e Relatórios conferem com os contratos.");
