// Falha se src/api/core.schema.d.ts não corresponder ao contrato atual (research R5, tasks T016).
import { execFileSync } from "node:child_process";
import { mkdtempSync, readFileSync, rmSync } from "node:fs";
import { tmpdir } from "node:os";
import { join } from "node:path";

const dir = mkdtempSync(join(tmpdir(), "eventhub-types-"));
const out = join(dir, "core.schema.d.ts");
try {
  execFileSync(
    process.execPath,
    [
      "node_modules/openapi-typescript/bin/cli.js",
      "../contracts/http/core.openapi.yaml",
      "-o",
      out,
    ],
    { stdio: "ignore" },
  );
  const normalize = (s) => s.replace(/\r\n/g, "\n");
  if (
    normalize(readFileSync(out, "utf8")) !==
    normalize(readFileSync("src/api/core.schema.d.ts", "utf8"))
  ) {
    console.error("src/api/core.schema.d.ts está desatualizado. Rode `npm run gen:types`.");
    process.exit(1);
  }
  console.log("Tipos do cliente conferem com contracts/http/core.openapi.yaml.");
} finally {
  rmSync(dir, { recursive: true, force: true });
}
