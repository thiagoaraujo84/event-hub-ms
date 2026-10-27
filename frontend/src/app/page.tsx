"use client";

import { useAuth } from "react-oidc-context";

export default function Home() {
  const auth = useAuth();
  return (
    <section className="flex flex-col gap-3">
      <h1 className="text-2xl font-semibold">EventHub</h1>
      <p>Gerenciamento de eventos acadêmicos e profissionais.</p>
      {!auth.isAuthenticated && <p>Entre para acessar sua área.</p>}
    </section>
  );
}
