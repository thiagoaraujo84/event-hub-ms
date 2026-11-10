// Aliases dos schemas gerados de contracts/http/core.openapi.yaml (`npm run gen:types`).
import type { components } from "./core.schema";

type Schemas = components["schemas"];

export type Organization = Schemas["Organization"];
export type Event = Schemas["Event"];
export type EventInput = Schemas["EventInput"];
export type Activity = Schemas["Activity"];
export type ActivityInput = Schemas["ActivityInput"];
export type Status = Schemas["Status"];
export type Problem = Schemas["Problem"];
