# Checklist de qualidade dos contratos — Relatórios (S10)

Criado em 2026-11-14. Referências [spec](../spec.md), [plano](../plan.md) e
[contrato HTTP](../../../contracts/http/reports.openapi.yaml).

As marcações registram revisão dos requisitos dos contratos. Testes executados
e resultados devem ser registrados em tasks.md e quickstart.md.

## Consulta HTTP

- [x] API001 Rota, método, UUID do evento, autenticação e role necessária estão definidos de modo consistente.
- [x] API002 limit/offset têm padrões, limites e comportamento para entradas inválidas e página vazia.
- [x] API003 A ordenação estável das atividades e os totais independentes da página estão definidos.
- [x] API004 Contagens, capacidade, conflitos, cobertura e campos null possuem schemas e significado claros.
- [x] API005 collectionStartedAt, lastUpdatedAt e generatedAt têm formato e semântica definidos.
- [x] API006 Respostas de erro usam RFC 9457 e distinguem token inválido, role insuficiente e evento inacessível.
- [x] API007 Propagação de correlationId e respostas sanitizadas estão definidas para sucesso e falha.
- [x] API008 Saúde interna, critérios 200/503 e exposição pelo Gateway estão coerentes com o plano.

## Eventos e integração

- [x] API009 Exchanges e routing keys suportadas estão enumeradas e correspondem a schemas compartilhados existentes.
- [x] API010 Envelope, aggregateId, aggregateVersion, messageId e compatibilidade com campos adicionais têm validação definida.
- [x] API011 Ordem trocada e versões independentes preservam pagamentos e inscrições até o relacionamento local.
- [x] API012 Mensagem malformada, tentativas, TTLs, DLQ e transferência confirmada antes do ACK estão especificados.
- [x] API013 Retry e DLQ usam recursos próprios e respeitam as permissões do usuário reports.
- [x] API014 Mudanças futuras de S5/S7/S8 exigem contratos e testes de produtor/consumidor correspondentes.
- [x] API015 Tipos da interface derivam do OpenAPI e a tela comunica o alcance histórico e a indisponibilidade das métricas.

## Referências da revisão técnica local

Revisado em 2026-11-14. API001–008 correspondem a FR-001/002/008/011, às seções
Consulta e segurança do plano e ao OpenAPI. API009–014 correspondem à tabela
de eventos, à topologia e transações do plano, a FR-003/004/006 e a F01–F03.
API015 corresponde a FR-009/012 e I09, cuja implementação permanece pendente.
