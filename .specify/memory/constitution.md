# EventHub Constitution

## Core Principles

### I. Especificação Normativa Primeiro
`docs/PRD.md` e `docs/ADR.md` são a fonte de verdade do sistema; o diagrama C4 em
`docs/Arquitetura-Diagrama-C4-N2.mmd` DEVE refletir ambos. Código, testes e tarefas DEVEM
rastrear requisitos (RF, RI, RN, RQ) pelos seus identificadores. Uma divergência entre código e
especificação DEVE ser resolvida atualizando a especificação (ou um ADR substituto) antes de ser
considerada válida. Decisões arquiteturais novas DEVEM ser registradas como ADR.
*Rationale:* o trabalho é avaliado pela adequação e justificativa arquitetural; documentação
divergente invalida a evidência.

### II. Propriedade de Dados por Serviço (NON-NEGOTIABLE)
Cada serviço é dono exclusivo dos seus dados (ADR-002). Um serviço NÃO DEVE ler ou escrever no
banco de outro. Dados alheios chegam apenas por API ou por evento, como réplica ou projeção
local. Cada serviço DEVE usar credenciais de banco próprias.
*Rationale:* preserva autonomia e evolução independente; o acesso cruzado quebra a decomposição.

### III. Comunicação Assíncrona, Idempotente e Confiável
Entre serviços, a comunicação DEVE ser por RabbitMQ (ADR-003); HTTP é reservado a clientes.
Eventos DEVEM seguir o envelope versionado do ADR-008 e NÃO DEVEM conter dados pessoais além de
identificadores. Todo consumidor e todo comando DEVEM ser idempotentes (deduplicação por
`messageId` ou `Idempotency-Key`). Réplicas e projeções DEVEM aplicar um evento só se o
`aggregateVersion` for maior que o local (ADR-008). Eventos de Núcleo, Inscrições e Pagamentos
DEVEM usar Transactional Outbox (ADR-006). Mudança incompatível de contrato DEVE criar nova versão do tipo.
*Rationale:* entrega pelo menos uma vez exige idempotência; falha de um consumidor não pode
afetar a operação principal.

### IV. Invariantes de Consistência (NON-NEGOTIABLE)
- A ocupação NUNCA pode superar a capacidade; a reserva DEVE ser atômica no banco (ADR-007).
- Uma inscrição paga SÓ pode ser confirmada após pagamento aprovado, confirmado por webhook
  autenticado e processado de forma idempotente (ADR-005). Criar uma cobrança NUNCA confirma.
- Toda transição de estado DEVE seguir as máquinas de estado do PRD §8; transições não listadas
  DEVEM ser recusadas, e liberação de vaga ocorre na mesma transação da mudança de estado.
- Falhas de Notificações, Relatórios ou Certificados NÃO DEVEM desfazer uma inscrição confirmada.
*Rationale:* são as regras RN01–RN05 e RQ04; sua violação é falha do sistema, não de qualidade.

### V. Testes e Evidências (NON-NEGOTIABLE)
Regras de negócio e invariantes de consistência DEVEM ter teste escrito antes da implementação,
visto falhar e depois passar. Os cenários T01–T35 do PRD §13 DEVEM ser cobertos por testes
reproduzíveis, incluindo concorrência, idempotência, falha de dependência e autorização. Testes
automatizados de pagamento DEVEM usar o stub do Asaas, e NÃO DEVEM validar apenas comportamento
de mocks. Teste que falha DEVE ser corrigido na causa raiz, mesmo que o código não seja o que o
quebrou. Evidências (logs, resultados) DEVEM ser reproduzíveis.
*Rationale:* o enunciado exige validação por teste; mocks isolados não provam consistência.

### VI. Segurança, Privacidade e Observabilidade
Operações protegidas DEVEM exigir JWT válido e autorização de domínio em cada serviço; cabeçalhos
de identidade vindos do cliente NÃO DEVEM ser confiados (ADR-004). Segredos DEVEM vir de variáveis
de ambiente e NÃO DEVEM estar no repositório, em imagens, no frontend ou em logs. Nome, CPF/CNPJ,
endereço e e-mail NÃO DEVEM aparecer em eventos, logs ou banco de Pagamentos. Logs DEVEM ser
estruturados (JSON) e propagar `correlationId` e `registrationId` de ponta a ponta (RQ06).
*Rationale:* RQ06 e RQ07; os dados de cadastro são dados pessoais sob a LGPD.

## Restrições Técnicas e de Escopo

- **Stack:** Java/Spring Boot (Núcleo, Inscrições, Pagamentos); Python/FastAPI (Notificações,
  Certificados, Relatórios); Next.js (frontend); Keycloak; Spring Cloud Gateway atrás do Nginx;
  RabbitMQ; PostgreSQL com bancos separados por serviço; Docker Compose. Versões e bibliotecas
  estão fixadas no ADR-012 e NÃO DEVEM ser trocadas sem emendá-lo.
- **Provedor de pagamento:** somente o Asaas Sandbox. O ambiente de Produção NÃO DEVE ser chamado.
- **Fora de escopo:** estorno e reembolso, Kubernetes, nuvem paga, alta disponibilidade de produção
  e canal real de notificação.
- **Prioridades:** requisitos P1 NÃO DEVEM ser cortados; cortes de P2 seguem a ordem do PRD §12 e
  DEVEM ser declarados no relatório. Funcionalidade apenas modelada NÃO DEVE ser apresentada como
  implementada.
- **Simplicidade:** não adicionar funcionalidade, abstração ou padrão não exigido por um requisito
  ou ADR (YAGNI). Novas dependências DEVEM ser justificadas.
- **Migrações de banco:** todo schema DEVE ser criado e alterado só por migração versionada
  (Flyway nos serviços Java, Alembic nos Python, ADR-012), executada na subida do serviço com o
  usuário do próprio serviço (Princípio II).
  - Migração já aplicada é imutável: NÃO DEVE ser editada nem renomeada. A correção é uma nova
    migração (roll-forward); não há rollback automático nem script de undo.
  - Cada migração DEVE ser atômica. Mudança destrutiva (DROP, troca de tipo incompatível) em
    tabela com dados DEVE ser feita em duas etapas: expandir, e só depois contrair.
  - O estado aplicado DEVE ser verificável (`flyway_schema_history`, `alembic_version`), e o
    `quickstart.md` de cada spec com migração DEVE trazer o comando de conferência.
  - Seed por migração SÓ pode conter dados fictícios de desenvolvimento.
- **Reprodutibilidade:** o ambiente DEVE subir do zero seguindo o README, com `.env.example` sem
  segredos reais e dados de seed fictícios.
- Cada serviço DEVE expor API documentada em OpenAPI e verificação de saúde.

## Fluxo de Desenvolvimento e Quality Gates

- **Gitflow.** O repositório usa as branches:
  - `main`: código entregue; cada versão entregue recebe uma tag. NÃO DEVE receber commits diretos.
  - `develop`: integração contínua do próximo release.
  - `feature/*`: criada a partir de `develop` e integrada de volta a `develop` por pull request.
  - `chore/*`: criada a partir de `develop` para configuração e manutenção sem mudança de
    comportamento (repositório, ferramentas, dependências, CI); integrada de volta a `develop` por
    pull request.
  - `release/*`: criada a partir de `develop` para estabilização; integrada a `main` e a `develop`.
  - `hotfix/*`: criada a partir de `main` para correção urgente; integrada a `main` e a `develop`.
- Nenhuma branch DEVE receber commits diretos em `main` ou `develop`; mudanças chegam por pull
  request.
- **Especificação por fatia vertical, não por serviço.** Cada spec do Spec Kit DEVE cobrir uma
  capacidade de negócio de ponta a ponta (por exemplo, inscrição gratuita com reserva atômica, ou
  inscrição paga com Saga e Outbox), mesmo que atravesse vários serviços. NÃO DEVE existir uma spec
  por microsserviço. Cada spec DEVE listar os requisitos (RF, RN, RQ), os ADRs e os testes (T01–T35)
  que cobre. A pasta de um serviço é criada junto com o primeiro código que uma spec exigir dele,
  e NÃO antes.
- Commits usam prefixos convencionais (`docs:`, `chore:`, `feat:`, `fix:`, `test:`).
- Mudança que altere comportamento DEVE atualizar, no mesmo PR, o PRD, os ADRs e o diagrama
  afetados, e a matriz de rastreabilidade (PRD §15).
- Antes do merge: todos os testes passam, nenhuma regra dos Princípios II–IV é violada, nenhum
  segredo ou dado pessoal foi adicionado ao repositório, e o PR declara quais requisitos atende.
- Complexidade adicional (novo serviço, novo componente de infraestrutura) DEVE ter ADR.

## Governance

Esta constituição prevalece sobre outras práticas do projeto. Emendas exigem: proposta
documentada, aprovação da equipe, atualização da versão e, quando alterar princípios, plano de
migração para o que já foi produzido. Os ADRs registram decisões de arquitetura; a constituição
registra as regras permanentes que elas devem respeitar, e ambos NÃO DEVEM se contradizer.

**Versionamento:** MAJOR para remoção ou redefinição incompatível de princípio; MINOR para novo
princípio ou seção, ou ampliação material; PATCH para esclarecimentos e correções de redação.

**Conformidade:** todo PR e revisão DEVE verificar aderência aos Princípios I–VI. Desvios DEVEM
ser justificados no PR e, se permanentes, formalizados por emenda ou ADR.

**Version**: 1.3.0 | **Ratified**: 2026-10-26 | **Last Amended**: 2026-11-02
