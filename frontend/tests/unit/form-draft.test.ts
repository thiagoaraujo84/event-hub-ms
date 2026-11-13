import { act, renderHook } from "@testing-library/react";
import { describe, expect, it, vi } from "vitest";
import { useFormDraft } from "@/lib/form-draft";

const EMPTY = { title: "", price: "" };

describe("useFormDraft", () => {
  it("grava a cada mudança e restaura na montagem", () => {
    const first = renderHook(() => useFormDraft("/organizer/events/new?organizationId=1", EMPTY));
    act(() => first.result.current[1]({ title: "Semana", price: "25,5" }));
    expect(
      JSON.parse(sessionStorage.getItem("draft:/organizer/events/new?organizationId=1")!),
    ).toEqual({
      title: "Semana",
      price: "25,5",
    });
    first.unmount();

    const second = renderHook(() => useFormDraft("/organizer/events/new?organizationId=1", EMPTY));
    expect(second.result.current[0]).toEqual({ title: "Semana", price: "25,5" });
  });

  it("chaves diferentes não se misturam", () => {
    sessionStorage.setItem("draft:/a", JSON.stringify({ title: "A", price: "" }));
    const { result } = renderHook(() => useFormDraft("/b", EMPTY));
    expect(result.current[0]).toEqual(EMPTY);
  });

  it("clear() apaga o rascunho", () => {
    const { result } = renderHook(() => useFormDraft("/x", EMPTY));
    act(() => result.current[1]({ title: "X", price: "" }));
    act(() => result.current[2]());
    expect(sessionStorage.getItem("draft:/x")).toBeNull();
  });

  it("JSON inválido ou storage indisponível devolve vazio sem quebrar", () => {
    sessionStorage.setItem("draft:/y", "{quebrado");
    expect(renderHook(() => useFormDraft("/y", EMPTY)).result.current[0]).toEqual(EMPTY);

    const spy = vi.spyOn(Storage.prototype, "getItem").mockImplementation(() => {
      throw new Error("SecurityError");
    });
    const set = vi.spyOn(Storage.prototype, "setItem").mockImplementation(() => {
      throw new Error("QuotaExceeded");
    });
    const { result } = renderHook(() => useFormDraft("/z", EMPTY));
    expect(result.current[0]).toEqual(EMPTY);
    expect(() => act(() => result.current[1]({ title: "Z", price: "" }))).not.toThrow();
    spy.mockRestore();
    set.mockRestore();
  });

  it("só aceita os campos do formulário (mescla com os valores iniciais)", () => {
    sessionStorage.setItem("draft:/w", JSON.stringify({ title: "W", access_token: "segredo" }));
    const { result } = renderHook(() => useFormDraft("/w", EMPTY));
    expect(result.current[0]).toEqual({ title: "W", price: "" });
  });
});
