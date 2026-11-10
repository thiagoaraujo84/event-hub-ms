# Tasks: primeira entrega de avisos de confirmação (S6)

**Status**: primeira fatia de confirmação implementada e verificada. Requisitos FR e SC referem-se a `spec.md`. As tarefas abaixo cobrem somente esta entrega; RF08 completo continua pendente dos demais avisos.

**Progresso em 2026-11-10**: 61 testes passaram, incluindo PostgreSQL/RabbitMQ/Keycloak reais, erros de rede/broker e encerramento real de processos de teste. Smoke, promoção, contratos reais, concorrência, recuperação e busca de segredos passaram. Ver quickstart.md e review.md.

## 1. Preparação

- [x] T001 Conferir dependências auxiliares e suas APIs oficiais, justificar escolhas no research/ADR afetado e fixar versões; não trocar a stack do ADR-012.
- [x] T002 Criar `notifications/` junto com o primeiro código: pyproject, pacote, configuração e testes; gerar uv.lock e comprovar instalação congelada (FR-015).
- [x] T003 Criar modelos e migração Alembic conforme `data-model.md`; testar aplicação em banco vazio e unicidade/constraints em PostgreSQL real (FR-005, FR-006).

## 2. Contratos e destinatário

- [x] T004 Testar envelope, campos extras compatíveis, payload inválido e validação pelo JSON Schema compartilhado; implementar modelos de entrada (FR-002, FR-013).
- [x] T005 Testar client credentials e resolução por participantId com Keycloak real, usuário inexistente, e-mail ausente, segredo incorreto e timeout; implementar cliente sem persistir nem logar dados pessoais (FR-003, FR-010).

## 3. Entrega e idempotência

- [x] T006 Escrever teste de sucesso e histórico de falha; implementar registro de tentativa anterior à consulta e entrega simulada transacional (FR-004 a FR-006).
- [x] T007 Testar duplicata sequencial/concorrente, sucesso concorrente com falha, queda antes do commit e queda entre commit e ACK. Garantir uma entrega e ausência de rebaixamento de DELIVERED (T10, SC-002).

## 4. RabbitMQ e recuperação

- [x] T008 Testar declaração independente de topologia, binding exclusivo de confirmed e fila durável; implementar consumo com ACK manual e prefetch (FR-001, FR-009).
- [x] T009 Testar os três TTLs e x-attempt, confirms e mandatory; implementar retry e DLQ preservando mensagem (FR-007, FR-008).
- [x] T010 Testar nack, return, timeout, banco indisponível e queda entre publicação e ACK; verificar recuperação sem perda nem loop imediato e sem duplicação da entrega (FR-008).
- [x] T011 Testar mensagem inválida diretamente na DLQ, sem log de corpo; implementar política de contrato malformado (FR-013).
- [x] T012 Demonstrar consulta ao Keycloak indisponível, quatro tentativas de negócio, histórico, DLQ e reprocessamento manual após recuperação, mantendo inscrição inalterada (T24, SC-003). Endereço com conexão recusada somente no consumidor de teste; demais serviços reais permanecem ativos.

## 5. Aplicação e operação

- [x] T013 Testar saúde 200/503 contra `contracts/http/notifications.openapi.yaml`; implementar FastAPI/lifespan, encerramento e reconexão. Não criar rota no Gateway (FR-014).
- [x] T014 Testar logs JSON e isolamento de contexto entre mensagens; implementar correlationId/registrationId e sanitização (FR-011, T13, T21).
- [x] T015 Criar Dockerfile independente e serviço Compose, healthcheck com biblioteca padrão Python e configuração por ambiente; migrações antes do consumidor. Não tornar Inscrições/Gateway dependentes de Notificações (FR-012, FR-015).

## 6. Aceite integrado e documentação

- [x] T016 Criar teste integrado com API Java, PostgreSQL, RabbitMQ e Keycloak reais; validar contrato e entrega simulada, incluindo confirmação após promoção gratuita sem segundo aviso (T13, SC-004).
- [x] T017 Parar consumidor com fila existente, confirmar inscrição e retomar; cobrir ausência de rota e recuperação pela outbox sem outra rota ligada (T09, SC-001). Na stack do usuário, preserva-se a fila e restaura-se o binding; fila de destino inexistente também é testada no broker isolado.
- [x] T018 Escrever `scripts/s6-smoke.sh` e quickstart executável conforme `quickstart.md`; ler somente registros do próprio serviço para comprovar entregas (T14).
- [x] T019 Atualizar README, configuração de ambiente, docs/ADR e matriz/diagrama afetados; manter RF08 parcial e registrar decisões pendentes da spec.
- [x] T020 Executar suíte Python, integração pertinente, validação de contratos e busca de segredos/logs; registrar resultados reais e limitações, sem marcar evidência não executada.

**Evidências adicionais:** `test_crash_windows_integration.py` termina processos próprios antes do commit, depois do commit/antes do ACK e depois da republicação/antes do ACK, além de testar finalizadores concorrentes e falha real de conexão ao banco. `test_broker_integration.py` cobre nack por fila cheia, deadline de publicação, retorno de destino inexistente e corpo inválido na DLQ com captura efetiva do logger. `test_keycloak_integration.py` cobre os erros especificados com sockets reais. Os scripts de contrato e roteamento completam a prova com o produtor Java. Não há nova API ou novo tipo de aviso neste fechamento.

**Ordem**: preparação → contratos/destinatário → entrega → mensageria → aplicação/Compose → aceite. Falha de dependência, concorrência e contratos exigem evidência além de mocks. Não avançar para envio real ou novos tipos de aviso sem atualizar o escopo.
