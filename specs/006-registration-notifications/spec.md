# Feature Specification: Inscrição confirmada gera aviso simulado e confiável (S6 — primeira entrega)

**Feature Branch**: `feature/006-registration-notifications`

**Created**: 2026-11-10

**Status**: Draft — primeira entrega da S6; não representa conclusão integral de RF08.

**Input**: Implementar notificações em Python, começando pelos eventos de inscrições já disponíveis.

**Base examinada**: `develop`, commit `7e63c8a3ab8d77d23d7b7be282273cf97d54ae5a`, consultado em 2026-11-10.

**Rastreabilidade**: RF08 (parcial), RN05, RQ03, RQ05, RQ06, RQ07 e RQ08; ADR-001, ADR-002, ADR-003, ADR-004, ADR-008, ADR-009, ADR-011 e ADR-012; testes T09, T10, T13 e T24, com verificações transversais T14 e T21. A demonstração de isolamento de falhas de RQ03 é P1; RF08 é P2.

## Escopo e fontes

Esta fatia acompanha uma inscrição confirmada no serviço Java até o registro de uma entrega simulada no serviço Python. A confirmação tem três origens, todas publicadas como `registration.confirmed.v1`: inscrição gratuita com vaga, promoção gratuita da lista de espera e pagamento aprovado (S4, `PaymentResults`); a S6 trata as três da mesma forma. Inclui resolução do destinatário no Keycloak, persistência, idempotência, recuperação de falhas e correlação de logs.

As fontes normativas são `docs/PRD.md` (RF08, RN05, §9, §12.1 e §13) e `docs/ADR.md` (especialmente ADR-003, ADR-004, ADR-008 e ADR-012). Os contratos executáveis ficam em `contracts/`; esta spec não redefine seus campos.

O número `006` identifica esta pasta e a branch de trabalho. O identificador funcional S6 vem do plano de entregas do PRD; os dois números não devem ser usados como equivalentes em outras specs.

### Disponível na base

| Artefato | Uso nesta entrega |
|---|---|
| `contracts/events/registration.confirmed.v1.json` | Contrato consumido, sem alteração incompatível. |
| `registrations/src/main/java/eventhub/registrations/registration/RegistrationService.java` | Produz confirmação de inscrição gratuita. |
| `registrations/src/main/java/eventhub/registrations/waitlist/WaitlistPromotion.java` | Produz promoção seguida de confirmação. |
| `registrations/src/main/java/eventhub/registrations/registration/PaymentResults.java` | Produz confirmação após pagamento aprovado (S4). |
| `common/src/main/java/eventhub/common/outbox/OutboxConfig.java` e `OutboxPublisher.java` | Publicação de `registrations.events` por Inscrições (outbox; extraídos para `common/` na S4). |
| `common/src/main/java/eventhub/common/messaging/ConsumerTopology.java` e `ConsumerRetry.java` | Referência Java de topologia e contador de retry; a implementação Python deve obedecer ao ADR-003. |
| `infra/rabbitmq/provision.sh` | Cria as exchanges de eventos e um usuário do broker por serviço, inclusive `notifications` (S4, FR-034). |
| `infra/keycloak/eventhub-realm.json` | Cliente confidencial `notifications-service`, service account e role `view-users`. |
| `infra/postgres/init/01-databases.sh` | Banco e usuário `notifications` previstos. |

## User Scenarios & Testing

### User Story 1 — Confirmar inscrição com Notificações fora do ar (Priority: P1)

O participante confirma sua inscrição mesmo quando o consumidor Python está parado. Depois da recuperação, recebe uma entrega simulada persistida.

**Independent Test**: com a topologia durável já declarada, parar somente Notificações, criar uma inscrição gratuita pela API real, verificar `CONFIRMED`, iniciar o consumidor e verificar uma entrega concluída (T09, T13).

**Acceptance Scenarios**:

1. **Given** Notificações parado e sua fila existente, **When** uma inscrição é confirmada, **Then** a API conclui a inscrição e a mensagem aguarda na fila.
2. **Given** uma mensagem pendente, **When** o consumidor inicia, **Then** resolve o destinatário e persiste uma entrega simulada.
3. **Given** a fila ainda não declarada, **When** o produtor tenta publicar uma confirmação sem outra rota, **Then** a mensagem permanece recuperável na outbox; ao declarar a fila e retomar a publicação, a entrega é processada.
4. **Given** falha ou recuperação de Notificações, **Then** o serviço não altera inscrição, ocupação nem lista de espera.

### User Story 2 — Processar uma confirmação uma única vez (Priority: P2)

O participante não recebe uma nova entrega por causa de reentrega técnica da mesma mensagem.

**Independent Test**: publicar uma confirmação válida repetidamente, inclusive concorrentemente, e verificar uma única entrega concluída (T10).

**Acceptance Scenarios**:

1. **Given** uma mensagem já concluída, **When** o mesmo `messageId` reaparece, **Then** não ocorre nova entrega.
2. **Given** dois consumidores processando o mesmo `messageId`, **Then** a unicidade é garantida no banco.
3. **Given** queda após o commit e antes do ACK, **When** a mensagem é reentregue, **Then** o resultado persistido impede duplicação.
4. **Given** queda antes do commit da entrega, **When** há reentrega, **Then** o processamento pode concluir, sem registro prematuro de sucesso.
5. **Given** promoção gratuita, **When** são produzidos `promoted` e `confirmed`, **Then** esta primeira entrega notifica somente a confirmação, sem assinar `promoted`.

### User Story 3 — Recuperar falhas do Keycloak (Priority: P2)

A indisponibilidade da resolução do destinatário deixa uma tentativa registrada e não perde a confirmação.

**Independent Test**: interromper o acesso à Admin API, consumir uma confirmação e verificar retries e DLQ; restaurar a dependência e reprocessar a mensagem (T24).

**Acceptance Scenarios**:

1. **Given** timeout, erro HTTP ou destinatário ausente/inválido, **When** a resolução falha, **Then** não há sucesso e a tentativa é persistida com motivo técnico sanitizado.
2. **Given** falha recuperável, **When** o orçamento permite, **Then** a mensagem segue para retry com atraso configurado.
3. **Given** três retries esgotados, **Then** a mensagem fica na DLQ e a inscrição continua confirmada.
4. **Given** a dependência recuperada antes do esgotamento, **Then** a próxima tentativa conclui uma única entrega.
5. **Given** falha ao republicar no retry ou na DLQ, **Then** a mensagem original não é confirmada como transferida com sucesso.

## Requirements

### Functional Requirements

- **FR-001**: Consumir `registration.confirmed.v1` da exchange `registrations.events` (topic, durável, sem auto-delete), usando fila própria durável. A exchange é criada pelo provisionamento do broker (`infra/rabbitmq/provision.sh`); o serviço só liga a própria fila a ela e nunca a declara. A fila principal, as filas de retry, a DLQ e a exchange de retry pertencem só a Notificações. Não consumir a fila de outro serviço.
- **FR-002**: Validar envelope e payload pelo contrato `contracts/events/registration.confirmed.v1.json`. Preservar `messageId`, `correlationId`, `registrationId`, `activityId`, `participantId` e a versão recebida; aceitar campos adicionais compatíveis, conforme ADR-008.
- **FR-003**: Resolver o destinatário pelo `participantId`, usando client credentials do cliente `notifications-service` e `GET /admin/realms/{realm}/users/{id}` do Keycloak. Usar o e-mail previsto em RF08; não enviar mensagens para endereço fornecido arbitrariamente pelo produtor.
- **FR-004**: Registrar uma entrega simulada de confirmação no banco próprio `notifications`. Não realizar envio real de e-mail nem expor dados pessoais em logs ou eventos. O endereço resolvido pode permanecer apenas em memória nesta primeira entrega: nunca em banco, log, evento ou mensagem republicada para retry e DLQ.
- **FR-005**: Persistir estado e tentativas de entrega, incluindo identificadores, instante e resultado técnico sanitizado. Uma falha não pode ser marcada como entrega concluída nem como processamento concluído em `processed_events`.
- **FR-006**: Deduplicar por `messageId`, com restrição de unicidade persistida. Conclusão da entrega simulada e registro de processamento concluído devem ser atômicos; ACK somente após persistência bem-sucedida. Consultar `processed_events` antes de repetir efeitos ou depender novamente do Keycloak para uma mensagem concluída.
- **FR-007**: Implementar retry por filas TTL com atrasos padrão configuráveis de 5 s, 30 s e 2 min e contador próprio `x-attempt`, conforme ADR-003 atual. `x-attempt` ausente vale 0; valor inválido ou negativo é erro de contrato e vai à DLQ. Após a tentativa inicial e os três retries, encaminhar à DLQ. Não usar `x-death` como contador da republicação. Retry, DLQ e o retorno das filas de retry à fila principal (dead-letter) passam pela exchange direta própria `notifications.registrations.retry`, com o nome da fila de destino como chave; nunca pela exchange padrão.
- **FR-008**: Confirmar a mensagem original somente após comprovar a transferência para retry/DLQ. Comprovar é receber o publisher confirm positivo de uma publicação `mandatory` sem return, dentro do prazo configurado; nack, return, timeout ou desconexão não comprovam. Queda depois da republicação e antes do ACK gera mensagem duplicada, tolerada pela deduplicação. Falha de publicação, confirmação ou persistência deve manter uma via de recuperação por reentrega; duplicatas decorrentes dessa recuperação não podem duplicar a entrega simulada.
- **FR-009**: Declarar a própria topologia ao iniciar (filas, exchange de retry e ligações), sem depender da ordem de subida de Inscrições ou dos demais serviços; a exchange de origem vem do provisionamento do broker, que roda antes de Notificações (`rabbitmq-init` no Compose). Filas e mensagens devem sobreviver ao reinício; não expirar silenciosamente mensagens de negócio.
- **FR-010**: Configurar timeout finito para a Admin API e para obtenção de token. Não registrar senha, token, client secret, e-mail ou corpo da resposta do Keycloak. Falhas nessa dependência seguem FR-005 a FR-008.
- **FR-011**: Produzir logs JSON com `correlationId` e `registrationId` quando disponíveis, além de tipo, `messageId` e resultado. Restabelecer o contexto a cada mensagem e limpá-lo ao concluir, evitando mistura entre processamentos concorrentes (T13).
- **FR-012**: Não consultar bancos alheios nem executar escrita HTTP em Inscrições. Falha de notificação não desfaz confirmação nem libera vaga (RN05).
- **FR-013**: Mensagem malformada na routing key suportada não deve provocar loop de reentrega imediato: deve terminar na DLQ segundo política documentada no plano, sem marcar entrega bem-sucedida e sem registrar seu corpo em logs.
- **FR-014**: Expor verificação de saúde sem dados sensíveis e documentar a superfície HTTP em OpenAPI. Não criar API de envio arbitrário nem administração de notificações nesta primeira entrega. A rota e as condições de saúde serão fixadas no plano antes da implementação.
- **FR-015**: Construir o serviço independentemente, usando Python 3.13, FastAPI, Pydantic v2, SQLAlchemy 2, Alembic, `aio-pika`, `uv` com lockfile, pytest e Testcontainers (ADR-012). Segredos devem vir do ambiente: `NOTIFICATIONS_DB_PASSWORD`, `NOTIFICATIONS_CLIENT_SECRET` e `NOTIFICATIONS_RABBITMQ_PASSWORD` nunca ficam no repositório, em imagens, logs ou mensagens; valores de desenvolvimento existem só no `.env.example` e a allowlist da busca de segredos os aceita só por caminho e valor completos.
- **FR-016**: Documentar inicialização, teste integrado, interrupção do consumidor, inspeção de estado e reprocessamento manual da DLQ. Para uma nova rodada manual, preservar o `messageId` e reiniciar explicitamente o orçamento de retry; uma entrega já concluída continua deduplicada. Os roteiros de verificação (`scripts/s6-*`) usam a credencial de administração do broker só para inspecionar filas e simular falhas; o serviço nunca a usa.
- **FR-017**: Conectar ao RabbitMQ com o usuário próprio `notifications` (ADR-003, FR-034 da S4): configurar e escrever só em recursos `notifications.*`, ler só `notifications.*` e `registrations.events`, sem acesso à exchange padrão nem tag de administração. A credencial de administração fica restrita ao provisionamento e às verificações.

### Key Entities

- **Entrega simulada**: solicitação de aviso de confirmação, identificada pela mensagem de origem e vinculada à inscrição e ao participante; contém estado e instantes, sem exigir e-mail persistido.
- **Tentativa de entrega**: registro de uma execução, resultado e motivo sanitizado; tentativas falhas não substituem evidência de sucesso.
- **Mensagem processada**: deduplicação persistida de mensagens concluídas, com unicidade por `messageId`.

Nomes de tabelas, estados, limites de timeout, topologia exata e mecanismo de concorrência pertencem ao plano e ao modelo de dados; não estão implementados por esta spec.

## Success Criteria

- **SC-001 (T09)**: Em teste com consumidor parado, todas as inscrições válidas continuam `CONFIRMED`; após recuperação, cada mensagem de confirmação resulta em uma entrega simulada concluída em até 30 s depois de o consumidor voltar saudável.
- **SC-002 (T10)**: Reentregas sequenciais, pelo menos duas concorrentes do mesmo `messageId` e as três janelas de queda (antes do commit, depois do commit e antes do ACK, depois da republicação e antes do ACK) resultam em exatamente uma entrega concluída por `messageId`.
- **SC-003 (T24)**: Falha persistente do Keycloak produz tentativa inicial e três retries, na ordem retry.1 → retry.2 → retry.3 → DLQ com os atrasos configurados, termina na DLQ, deixa quatro tentativas persistidas e não modifica a inscrição. O critério é a contagem e a ordem; o instante exato de cada retry depende do TTL do broker e não é medido.
- **SC-004 (T13)**: Uma confirmação produzida pelo serviço Java real chega ao consumidor Python pelo RabbitMQ real, valida contra o schema e mantém `correlationId` e `registrationId` na entrega persistida e nas linhas de log de consumo, de resultado da tentativa e de transferência para retry ou DLQ.
- **SC-005 (T14)**: Um roteiro reproduzível inicia a integração a partir da base atual e demonstra sucesso, duplicata, recuperação e falha definitiva; não basta usar produtores ou dependências simulados como única evidência. O roteiro roda com Notificações no usuário restrito do broker e com um `.env` gerado do `.env.example` atual.
- **SC-006 (T21)**: Os artefatos adicionados e os logs dos cenários de aceite não contêm credenciais nem dados pessoais proibidos. A busca cobre CPFs, e-mails e endereços dos usuários de seed e de teste e os segredos do `.env`, em artefatos versionados, logs de todos os contêineres, banco `notifications` e mensagens de retry e DLQ.

## Cobertura da S6 e decisões pendentes

Esta primeira entrega não reduz o catálogo normativo de RF08. Os itens abaixo continuam necessários para discutir e completar a S6; não estão declarados implementados nem dispensados.

| Evento ou tema | Situação deste rascunho |
|---|---|
| `registration.confirmed.v1` | Incluído, tanto na confirmação direta quanto após promoção gratuita. |
| `registration.created.v1` | Contrato e produtor existem; proposta: avisar entrada em `WAITLISTED`, sem repetir confirmação quando nasce `CONFIRMED`. Política a alinhar. |
| `registration.promoted.v1` | Contrato e produtor existem; a confirmação gratuita usa o aviso de `confirmed`. Com `status` `PENDING_PAYMENT` (promoção paga, S4) não há aviso nesta entrega: a confirmação após o pagamento já é avisada por `confirmed`; um aviso de "vaga reservada, pague até X" é decisão pendente. |
| `registration.cancelled.v1` | Contrato e produtor existem para cancelamento pelo participante; próximo incremento de avisos, ainda fora desta primeira entrega. |
| `registration.expired.v1` e eventos de pagamento | Dependem dos contratos e produtores das entregas de pagamentos; integração futura, sem inventar campos ausentes. |
| Publicação/cancelamento de evento, cancelamento de atividade e conflito de capacidade | O catálogo inclui Notificações, mas os payloads não definem diretamente um participante destinatário. Definir público, fonte dos destinatários e comportamento antes de assinar essas routing keys. |
| Texto dos avisos | Proposta inicial: confirmação genérica por identificadores; não inventar nome da atividade, indisponível no contrato. |

Todos os itens pendentes desta tabela pertencem a incrementos desta mesma spec (S6, dona: equipe de Notificações); cada um é decidido e registrado aqui, com contrato e destinatário, antes de assinar a routing key correspondente.

## Assumptions e próximos artefatos

- A service account `notifications-service` tem `view-users`, que lê qualquer usuário do realm, não só participantes; é o mínimo que o Keycloak oferece para a Admin API e fica como risco aceito.
- Uma confirmação antiga ou fora de ordem gera aviso uma única vez por `messageId`; a `aggregateVersion` é registrada na entrega, não filtra mensagens.

- O canal é simulado, conforme RF08; não há SMTP, provedor pago ou garantia de entrega externa.
- O consumidor não mantém uma projeção do estado atual das inscrições. Não aplicar cegamente a regra de maior versão de projeção para descartar acontecimentos distintos; deduplicação desta entrega é por `messageId`.
- Os avisos podem atrasar ou chegar fora de ordem. Supressão de avisos antigos após cancelamento precisa de decisão explícita antes de implementar o incremento correspondente.
- Antes do código, produzir `plan.md`, `data-model.md`, contrato HTTP de saúde, tarefas e testes de aceite. Detalhar a atomicidade entre estado local e republicação, evitando declarar processamento exactly-once entre banco e broker.
- Atualizar README, Compose, configuração de ambiente e documentos normativos afetados no PR de implementação. Não reescrever o PRD para declarar RF08 integralmente entregue por esta fatia.
- Implementação inicial disponível em `notifications/`, com dependências fixadas e configuração Compose. Evidências locais/integradas e casos adicionais abertos estão em `quickstart.md` e `tasks.md`; esta spec não declara a S6 completa.
