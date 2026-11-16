"use client";

import { useAuth } from "react-oidc-context";
import { Programme } from "@/components/Programme";

/** Sem sessão: boas-vindas; com sessão: a programação (S13 FR-006, clarificação 3). */
export default function Home() {
  const auth = useAuth();
  if (auth.isAuthenticated) return <Programme />;
  return (
    <section className="flex flex-col gap-3">
      <h1 className="text-2xl font-semibold">EventHub</h1>
      <p>Gerenciamento de eventos acadêmicos e profissionais.</p>
      <p>Entre para ver a programação e se inscrever nas atividades.</p>
    </section>
  );
}
