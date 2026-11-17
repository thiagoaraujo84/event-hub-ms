import { setupWorker } from "msw/browser";
import { seedDemo } from "./db";
import { handlers } from "./handlers";

// Só no `next dev`: os testes (mocks/node.ts) começam sem programação.
seedDemo();

export const worker = setupWorker(...handlers);
