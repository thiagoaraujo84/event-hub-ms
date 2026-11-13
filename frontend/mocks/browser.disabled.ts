// Substitui mocks/browser.ts no build de produção (next.config.ts). Nunca é usado
// de fato, porque o MockProvider só liga o dublê com NEXT_PUBLIC_API_MOCKING=enabled.
export const worker = {
  start(): Promise<void> {
    return Promise.reject(new Error("O dublê do Núcleo não existe neste build."));
  },
};
