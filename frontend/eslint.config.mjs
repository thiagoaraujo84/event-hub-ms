import { defineConfig, globalIgnores } from "eslint/config";
import nextVitals from "eslint-config-next/core-web-vitals";
import nextTs from "eslint-config-next/typescript";

const eslintConfig = defineConfig([
  ...nextVitals,
  ...nextTs,
  // Override default ignores of eslint-config-next.
  globalIgnores([
    // Default ignores of eslint-config-next:
    ".next/**",
    "out/**",
    "build/**",
    "next-env.d.ts",
    // Gerado pelo `msw init` (só em desenvolvimento) e pelo openapi-typescript.
    "public/mockServiceWorker.js",
    "src/api/core.schema.d.ts",
    "test-results/**",
  ]),
]);

export default eslintConfig;
