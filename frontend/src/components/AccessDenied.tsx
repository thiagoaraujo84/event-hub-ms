import Link from "next/link";

export function AccessDenied() {
  return (
    <section className="flex flex-col gap-3 py-6">
      <h1 className="text-2xl font-semibold">Acesso negado</h1>
      <p>Você não tem permissão para acessar esta área.</p>
      <Link className="underline" href="/">
        Voltar ao início
      </Link>
    </section>
  );
}
