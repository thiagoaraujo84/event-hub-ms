import type { ApiFetch } from "./api-fetch";
import type { paths } from "./reports.schema";

export type EventReportData =
  paths["/reports/events/{eventId}"]["get"]["responses"][200]["content"]["application/json"];
const reportPath = "/reports/events/{eventId}" satisfies keyof paths;

export function createReportsApi(api: ApiFetch) {
  return {
    getEventReport: (eventId: string, limit = 50, offset = 0) =>
      api<EventReportData>("get", reportPath, { params: { eventId }, query: { limit: String(limit), offset: String(offset) } }),
  };
}

export type ReportsApi = ReturnType<typeof createReportsApi>;
