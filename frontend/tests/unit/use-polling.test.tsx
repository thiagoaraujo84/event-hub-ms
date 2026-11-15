// Consulta periódica (S14 research R4, FR-009): só ativa com pendência e com a aba visível,
// sem ciclos sobrepostos, parando ao desmontar.
import { act, renderHook } from "@testing-library/react";
import { afterEach, beforeEach, describe, expect, it, vi } from "vitest";
import { usePolling } from "@/lib/use-polling";

let visibility: DocumentVisibilityState = "visible";

beforeEach(() => {
  vi.useFakeTimers();
  visibility = "visible";
  vi.spyOn(document, "visibilityState", "get").mockImplementation(() => visibility);
});
afterEach(() => {
  vi.useRealTimers();
  vi.restoreAllMocks();
});

const tick = (ms: number) => act(() => vi.advanceTimersByTimeAsync(ms));

function setVisibility(value: DocumentVisibilityState) {
  visibility = value;
  act(() => {
    document.dispatchEvent(new Event("visibilitychange"));
  });
}

describe("usePolling", () => {
  it("chama refresh a cada 3000 ms enquanto ativo", async () => {
    const refresh = vi.fn().mockResolvedValue(undefined);
    renderHook(() => usePolling(refresh, true));
    await tick(2_999);
    expect(refresh).not.toHaveBeenCalled();
    await tick(1);
    expect(refresh).toHaveBeenCalledTimes(1);
    await tick(3_000);
    expect(refresh).toHaveBeenCalledTimes(2);
  });

  it("não chama quando inativo e para quando deixa de estar ativo", async () => {
    const refresh = vi.fn().mockResolvedValue(undefined);
    const { rerender } = renderHook(({ active }) => usePolling(refresh, active), {
      initialProps: { active: false },
    });
    await tick(10_000);
    expect(refresh).not.toHaveBeenCalled();
    rerender({ active: true });
    await tick(3_000);
    expect(refresh).toHaveBeenCalledTimes(1);
    rerender({ active: false });
    await tick(10_000);
    expect(refresh).toHaveBeenCalledTimes(1);
  });

  it("para ao desmontar", async () => {
    const refresh = vi.fn().mockResolvedValue(undefined);
    const { unmount } = renderHook(() => usePolling(refresh, true));
    unmount();
    await tick(10_000);
    expect(refresh).not.toHaveBeenCalled();
  });

  it("não consulta com a aba oculta e consulta uma vez ao voltar", async () => {
    const refresh = vi.fn().mockResolvedValue(undefined);
    renderHook(() => usePolling(refresh, true));
    setVisibility("hidden");
    await tick(10_000);
    expect(refresh).not.toHaveBeenCalled();
    setVisibility("visible");
    await tick(0);
    expect(refresh).toHaveBeenCalledTimes(1);
  });

  it("não sobrepõe ciclos: um refresh lento adia o próximo", async () => {
    let finish: () => void = () => {};
    const refresh = vi.fn(
      () =>
        new Promise<void>((resolve) => {
          finish = resolve;
        }),
    );
    renderHook(() => usePolling(refresh, true));
    await tick(3_000);
    expect(refresh).toHaveBeenCalledTimes(1);
    await tick(10_000);
    expect(refresh).toHaveBeenCalledTimes(1);
    await act(async () => finish());
    await tick(3_000);
    expect(refresh).toHaveBeenCalledTimes(2);
  });

  it("conta falhas seguidas e zera no sucesso", async () => {
    const refresh = vi
      .fn()
      .mockRejectedValueOnce(new Error("a"))
      .mockRejectedValueOnce(new Error("b"))
      .mockResolvedValue(undefined);
    const { result } = renderHook(() => usePolling(refresh, true));
    await tick(3_000);
    expect(result.current.failures).toBe(1);
    await tick(3_000);
    expect(result.current.failures).toBe(2);
    await tick(3_000);
    expect(result.current.failures).toBe(0);
  });
});
