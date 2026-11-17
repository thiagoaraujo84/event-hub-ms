// FR-020: o dublê do Núcleo (MSW) não pode estar no build usado no ambiente integrado.
import { existsSync, readdirSync, readFileSync, statSync } from "node:fs";
import { join } from "node:path";

const OUT = "out";
if (!existsSync(OUT)) {
  console.error("Pasta out/ não encontrada. Rode `npm run build` antes.");
  process.exit(1);
}

const offenders = [];
if (existsSync(join(OUT, "mockServiceWorker.js"))) offenders.push("out/mockServiceWorker.js");

function walk(dir) {
  for (const name of readdirSync(dir)) {
    const path = join(dir, name);
    if (statSync(path).isDirectory()) walk(path);
    else if (
      path.endsWith(".js") &&
      /setupWorker|mockServiceWorker/.test(readFileSync(path, "utf8"))
    )
      offenders.push(path);
  }
}
walk(OUT);

if (offenders.length) {
  console.error("O dublê do Núcleo vazou para o build:\n" + offenders.join("\n"));
  process.exit(1);
}
console.log("Build sem dublê (MSW ausente).");
