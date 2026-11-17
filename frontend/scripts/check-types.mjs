// Falha se os tipos gerados em src/api/ não corresponderem aos contratos atuais
// (S12 research R5; S13 research R1; S14 research R1): core, registrations, payments e reports.
import { execFileSync } from "node:child_process";
import { mkdtempSync, readFileSync, rmSync } from "node:fs";
import { tmpdir } from "node:os";
import { join } from "node:path";

const PAIRS = [
  ["../contracts/http/core.openapi.yaml", "src/api/core.schema.d.ts"],
  ["../contracts/http/registrations.openapi.yaml", "src/api/registrations.schema.d.ts"],
  ["../contracts/http/payments.openapi.yaml", "src/api/payments.schema.d.ts"],
  ["../contracts/http/reports.openapi.yaml", "src/api/reports.schema.d.ts"],
];

const normalize = (s) => s.replace(/\r\n/g, "\n");
const dir = mkdtempSync(join(tmpdir(), "eventhub-types-"));
let stale = false;
try {
  for (const [contract, generated] of PAIRS) {
    const out = join(dir, "out.d.ts");
    execFileSync(
      process.execPath,
      ["node_modules/openapi-typescript/bin/cli.js", contract, "-o", out],
      { stdio: "ignore" },
    );
    if (normalize(readFileSync(out, "utf8")) !== normalize(readFileSync(generated, "utf8"))) {
      console.error(
        `${generated} está desatualizado em relação a ${contract}. Rode \`npm run gen:types\`.`,
      );
      stale = true;
    } else {
      console.log(`${generated} confere com ${contract}.`);
    }
  }
} finally {
  rmSync(dir, { recursive: true, force: true });
}
if (stale) process.exit(1);
