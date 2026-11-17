// Aliases dos schemas gerados dos contratos (`npm run gen:types`):
// contracts/http/core.openapi.yaml (Núcleo), contracts/http/registrations.openapi.yaml (Inscrições, S13)
// e contracts/http/payments.openapi.yaml (Pagamentos, S14).
import type { components } from "./core.schema";
import type { components as RegistrationsComponents } from "./registrations.schema";
import type { components as PaymentsComponents } from "./payments.schema";

type Schemas = components["schemas"];
type RegistrationsSchemas = RegistrationsComponents["schemas"];

export type Organization = Schemas["Organization"];
export type Event = Schemas["Event"];
export type EventInput = Schemas["EventInput"];
export type Activity = Schemas["Activity"];
export type ActivityInput = Schemas["ActivityInput"];
export type Status = Schemas["Status"];
export type Problem = Schemas["Problem"];

export type Availability = RegistrationsSchemas["Availability"];
export type Registration = RegistrationsSchemas["Registration"];
export type RegistrationStatus = Registration["status"];
export type RegistrationRequest = RegistrationsSchemas["RegistrationRequest"];

export type Payment = PaymentsComponents["schemas"]["Payment"];
export type PaymentStatus = Payment["status"];
