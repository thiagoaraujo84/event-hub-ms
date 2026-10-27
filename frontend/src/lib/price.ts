// Preço no contrato: string decimal "0.00" (research R5). A digitação aceita vírgula.
// Só operações de texto: nada de ponto flutuante no caminho até a API.

/** "25,5" -> "25.50"; "1.234,56" -> "1234.56"; inválido ou negativo -> null. */
export function parsePrice(input: string): string | null {
  let s = input.replace(/R\$|\s/g, "");
  if (s.includes(",")) s = s.replace(/\./g, "").replace(",", ".");
  const match = /^(\d{1,7})(?:\.(\d{1,2}))?$/.exec(s);
  if (!match) return null;
  const integer = match[1].replace(/^0+(?=\d)/, "");
  const fraction = (match[2] ?? "").padEnd(2, "0");
  return `${integer}.${fraction}`;
}

/** "25.50" -> "R$ 25,50" */
export function formatPrice(price: string): string {
  return new Intl.NumberFormat("pt-BR", { style: "currency", currency: "BRL" }).format(
    Number(price),
  );
}

/** "25.50" -> "25,50", para preencher o campo a partir de um valor do contrato. */
export function toPriceInput(price: string): string {
  return price.replace(".", ",");
}

export const isFree = (price: string) => /^0+\.00$/.test(price);
