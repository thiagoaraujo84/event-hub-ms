// PaymentInfo: textos estáveis do pagamento (contracts/ui-routes §3, S14 research R3).
import { render, screen } from "@testing-library/react";
import userEvent from "@testing-library/user-event";
import { describe, expect, it, vi } from "vitest";
import { PaymentInfo } from "@/components/PaymentInfo";
import { formatDateTime } from "@/lib/datetime";

const EXPIRES = "2027-03-01T12:15:00Z";
const URL_ = "https://sandbox.asaas.com/i/abc";

describe("PaymentInfo", () => {
  it("creating: gerando cobrança e o prazo no fuso do navegador", () => {
    render(<PaymentInfo view={{ kind: "creating", expiresAt: EXPIRES }} onRetry={vi.fn()} />);
    expect(screen.getByText("Gerando cobrança…")).toBeInTheDocument();
    expect(screen.getByText(`Pagar até ${formatDateTime(EXPIRES)}`)).toBeInTheDocument();
    expect(screen.queryByRole("link")).not.toBeInTheDocument();
  });

  it("payable: link Pagar fatura em nova aba, sem referrer", () => {
    render(
      <PaymentInfo view={{ kind: "payable", url: URL_, expiresAt: EXPIRES }} onRetry={vi.fn()} />,
    );
    const link = screen.getByRole("link", { name: "Pagar fatura" });
    expect(link).toHaveAttribute("href", URL_);
    expect(link).toHaveAttribute("target", "_blank");
    expect(link.getAttribute("rel")).toEqual(expect.stringContaining("noopener"));
    expect(link.getAttribute("rel")).toEqual(expect.stringContaining("noreferrer"));
    expect(screen.getByText(`Pagar até ${formatDateTime(EXPIRES)}`)).toBeInTheDocument();
  });

  it("overdue: prazo encerrado, sem link", () => {
    render(<PaymentInfo view={{ kind: "overdue" }} onRetry={vi.fn()} />);
    expect(screen.getByText("Prazo encerrado; aguardando o sistema")).toBeInTheDocument();
    expect(screen.queryByRole("link")).not.toBeInTheDocument();
  });

  it("unavailable: link indisponível, Tentar de novo chama onRetry, prazo continua", async () => {
    const onRetry = vi.fn();
    render(<PaymentInfo view={{ kind: "unavailable", expiresAt: EXPIRES }} onRetry={onRetry} />);
    expect(screen.getByText("Link de pagamento indisponível no momento")).toBeInTheDocument();
    expect(screen.getByText(`Pagar até ${formatDateTime(EXPIRES)}`)).toBeInTheDocument();
    await userEvent.click(screen.getByRole("button", { name: "Tentar de novo" }));
    expect(onRetry).toHaveBeenCalledTimes(1);
  });

  it("receipt: link Ver fatura", () => {
    render(<PaymentInfo view={{ kind: "receipt", url: URL_ }} onRetry={vi.fn()} />);
    expect(screen.getByRole("link", { name: "Ver fatura" })).toHaveAttribute("href", URL_);
  });

  it("forbidden: Acesso negado, sem link nem Tentar de novo (FR-016)", () => {
    render(<PaymentInfo view={{ kind: "forbidden" }} onRetry={vi.fn()} />);
    expect(screen.getByText("Acesso negado")).toBeInTheDocument();
    expect(screen.queryByRole("link")).not.toBeInTheDocument();
    expect(screen.queryByRole("button")).not.toBeInTheDocument();
  });

  it("none: nada", () => {
    const { container } = render(<PaymentInfo view={{ kind: "none" }} onRetry={vi.fn()} />);
    expect(container).toBeEmptyDOMElement();
  });
});
