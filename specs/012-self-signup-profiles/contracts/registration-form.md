# Contrato do formulário de cadastro e do token (S11)

O cadastro continua na tela do Keycloak (`/auth/realms/eventhub/...`, aberta a partir do login). Este documento fixa o que essa tela aceita e o que o token passa a carregar. Não é contrato público de API: é a fronteira entre o realm e o Núcleo.

## 1. Campos do formulário

| Campo | Rótulo na tela | Obrigatório | Validação |
|---|---|---|---|
| `email` | E-mail | sim | formato de e-mail; único no realm; é o login |
| `firstName`, `lastName` | Nome, Sobrenome | sim | até 255 caracteres |
| `password`, `password-confirm` | Senha | sim | política padrão do realm |
| `cpfCnpj` | CPF/CNPJ | sim | 11 ou 14 dígitos, sem pontuação, **com dígitos verificadores válidos**; sequência repetida é inválida |
| `postalCode` | CEP | sim | 8 dígitos, sem hífen |
| `address`, `addressNumber`, `province`, `cityName` | Logradouro, Número, Bairro, Cidade | sim | até 255 caracteres |
| `complement` | Complemento | não | até 255 caracteres |
| `state` | UF | sim | duas letras maiúsculas |
| `accountType` | Perfil | não | `PARTICIPANT` (padrão) ou `ORGANIZER` |
| `organizationName` | Nome da organização | só se `accountType = ORGANIZER` | 1 a 120 caracteres úteis (sem contar espaços nas pontas) |

Mensagens de erro são literais em português, por campo, e o formulário volta preenchido (menos a senha). Cadastro recusado não cria usuário, papel nem organização.

## 2. Regras de concessão de papel

| `accountType` recebido | Papéis do usuário criado |
|---|---|
| ausente, vazio, desconhecido ou `PARTICIPANT` | `PARTICIPANT` (o padrão do realm) |
| `ORGANIZER` (com `organizationName` válido) | `PARTICIPANT` e `ORGANIZER` |
| `ADMIN` ou qualquer outro valor | tratado como desconhecido: só `PARTICIPANT` |

O cadastro nunca concede `ADMIN`. Para `PARTICIPANT`, `organizationName` é ignorado.

## 3. Claim no token

| Claim | Valor | Presente quando |
|---|---|---|
| `organization_name` | texto do atributo `organizationName` | o atributo existe e não é vazio (access token de qualquer cliente do realm, pelo client scope padrão `eventhub-organization`) |

O Núcleo usa o claim **somente** para criar a organização na primeira consulta de um `ORGANIZER` sem vínculo ([README.md](README.md)); não o usa para autorizar nada, e não o registra em log.

## 4. O que não muda

Login, logout, renovação, papéis de seed, usuários de seed, o cliente `eventhub-web` e os claims atuais permanecem. O realm segue com `eventsListeners: []`, então tentativas de cadastro e de login com erro não vão ao log do Keycloak.
