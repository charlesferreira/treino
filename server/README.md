# Treino: servidor

Backend do app Android: login (Google ou código no e-mail), sincronização dos treinos e o servidor MCP que o Claude usa como conector. Um serviço só no Cloud Run (`treino-api`, projeto `treino-app`, `southamerica-east1`), com o banco no Neon. É o mesmo caminho do Charles OS e do AnnuraDesk.

| Caminho | O que é |
|---|---|
| `POST /auth/google`, `POST /auth/email/start`, `POST /auth/email/verify` | login do app; devolve um token que dura um ano de uso |
| `POST /api/sync`, `GET /api/me`, `DELETE /api/me`, `POST /api/sign-out` | API do app |
| `/login`, `/account`, `/account/delete` | páginas web: login do conector e o link de apagar a conta que a Play pede |
| `/.well-known/oauth-*`, `/authorize`, `/token` | OAuth do conector (cliente fixo `treino`, PKCE S256) |
| `POST /mcp` | MCP sem estado, uma resposta JSON por chamada; `GET /mcp` responde 405 |

## Rodar local

```bash
cd server
npm ci
cp .env.example .env
createdb treino
npm run db:migrate
psql treino -c "create role treino_local_app login in role treino_app"
npm run allow -- <seu e-mail>
npm run dev
```

Sem `RESEND_API_KEY`, o código de login aparece no log. Testes: `npm test`, com `TEST_DATABASE_URL` apontando para um Postgres local que crie bancos e papéis. `npm run typecheck` confere os tipos.

## Quem pode entrar

Só os e-mails da tabela `allowed_emails`.

```bash
DATABASE_OWNER_URL='<url direta do dono>' npm run allow -- <email>
DATABASE_OWNER_URL='<url direta do dono>' npm run allow -- <email> --remove
```

O Google e o código chegam à mesma conta quando o e-mail é o mesmo.

## Sincronização

O Room continua sendo a fonte no celular, e o app funciona sem rede. Cada linha tem `updated_at` (milissegundos da última mudança), `deleted` (lápide) e, no servidor, `rev`, um número por pessoa que só cresce. O app manda as linhas que mudou e recebe as que têm `rev` acima do cursor que ele guarda, em páginas de 2.000. Quando a mesma linha muda nos dois lados, fica a mudança com o `updated_at` mais novo. Uma linha apagada no celular vai como lápide só com `{id, updated_at, deleted: true}`: o servidor marca a dele como apagada (se tiver e se a dele não for mais nova) e não cria nada quando nunca teve a linha. A chave de cada linha é `(user_id, id)`, porque o catálogo tem os mesmos ids nos dois celulares.

## Banco (Neon)

1. No Neon, crie o projeto `treino` na região `aws-sa-east-1`, no plano Free. Passando do limite, o plano Free suspende o banco em vez de cobrar.
2. O papel que o Neon cria é o dono. Rode as migrações com a **URL direta** dele (`DATABASE_OWNER_URL`).
3. Crie o papel do servidor, membro de `treino_app` e sem ser dono de nada:
   ```sql
   create role treino_server login password '<senha gerada>' in role treino_app;
   ```
4. A URL **pooled** de `treino_server` vai para o bundle como `DATABASE_URL`. O servidor se recusa a subir conectado como dono, como superusuário ou com BYPASSRLS, porque nesses casos a segurança por linha não vale.

## Google Cloud

Sempre com a conta `charles@annura.dev`. Os scripts já fixam a conta e o projeto.

1. `server/scripts/gcp-bootstrap.sh`: cria o projeto `treino-app` na org annura.dev, liga a conta de billing `014A3E-63D448-0150D1`, as APIs, o Artifact Registry (só as 3 imagens mais novas ficam), o bundle `treino-secrets`, as contas de serviço e o Workload Identity Federation para `charlesferreira/treino`. No fim ele imprime os três `gh` que configuram o repo.
2. `server/scripts/budget-setup.sh`: orçamento de 10 por mês, na moeda da conta de billing, com alertas por e-mail em 50%, 90% e 100%, e em 100% da previsão.
3. **Clientes OAuth** (APIs e serviços > Credenciais, depois de configurar a tela de consentimento como Externa, em teste, com os dois e-mails como testadores):
   - **Web**: o id é o `GOOGLE_WEB_CLIENT_ID`. Origem JavaScript autorizada: a URL do serviço (`https://treino-api-….run.app`). É o id que o app pede no Credential Manager e que a página `/login` usa.
   - **Android**: pacote `dev.charlesferreira.treino`, com o SHA-1 da chave de assinatura da Play (Play Console > Treino > Integridade do app > Assinatura do app). Crie um segundo cliente com o SHA-1 da chave de upload (`treino-release.jks`) para o APK instalado por `adb`.
4. Segredos, um de cada vez (o valor vem da área de transferência):
   ```bash
   pbpaste | server/scripts/secret-set.sh DATABASE_URL
   pbpaste | server/scripts/secret-set.sh RESEND_API_KEY
   pbpaste | server/scripts/secret-set.sh GOOGLE_WEB_CLIENT_ID
   openssl rand -base64 32 | tr -d '\n' | tee /dev/stderr | server/scripts/secret-set.sh CONNECTOR_CLIENT_SECRET
   ```
5. No repo: `gh secret set DATABASE_OWNER_URL --repo charlesferreira/treino` (a URL direta do dono, para as migrações) e, depois do primeiro deploy, `gh variable set PUBLIC_URL --repo charlesferreira/treino --body https://treino-api-….run.app`. Rode o deploy de novo para o `PUBLIC_URL` valer.

O deploy (`.github/workflows/server-deploy.yml`) roda a cada push na `main` que muda `server/`. Ele aplica as migrações, builda no GitHub Actions (sem Cloud Build), publica no Cloud Run com no máximo 2 instâncias e sem mínimo, confere que o `/health` responde o sha novo e mantém as 5 revisões mais novas. Sem `GCP_PROJECT_ID` no repo, ele avisa e para.

## E-mail (Resend)

1. No Resend, adicione o domínio `charlesferreira.dev` e crie no DNS dele os registros que o Resend mostrar (SPF, DKIM e o MX de retorno).
2. Crie uma API key com permissão só de envio, só nesse domínio, e coloque no bundle como `RESEND_API_KEY`.
3. O remetente é `Treino <treino@charlesferreira.dev>` (`MAIL_FROM` troca).

Assunto do e-mail: "Seu código do Treino: 123456". Texto: "Seu código para entrar no Treino é 123456. Ele vale por 10 minutos. Se não foi você que pediu, ignore este e-mail." Cada código vale 10 minutos e aceita 5 tentativas. São no máximo 5 envios por hora por e-mail e 20 por IP.

## Conector no Claude

Configurações > Conectores > Adicionar conector personalizado:

- URL: `https://treino-api-….run.app/mcp`
- Configurações avançadas: Client ID `treino`, Client Secret o `CONNECTOR_CLIENT_SECRET`.

Ao conectar, abre a página de login do Treino (Google ou código) e depois a tela Permitir. O token do conector vale 30 dias. As mudanças feitas pelo Claude chegam ao celular na próxima sincronização.

| Ferramenta | Faz |
|---|---|
| `get_training_status` | treino de hoje, próximo da fila, semana, último dia de cada treino |
| `list_workouts`, `list_sessions`, `get_session`, `get_exercise_progress`, `search_exercises` | leitura |
| `choose_workout` | escolhe o treino de um dia ("hoje faço o de quarta") |
| `rename_workout`, `reorder_workouts`, `create_workout`, `update_workout_items`, `delete_workout` | plano |
| `rename_exercise`, `create_exercise`, `replace_exercise` | exercícios |
| `log_session`, `update_session`, `delete_session` | dias registrados, inclusive avulsos (só corrida) |

Toda escrita leva `idempotency_key`: repetir a chamada com a mesma chave devolve a mesma resposta e não faz nada duas vezes.

## Custo

| Item | Conta | Por mês |
|---|---|---|
| Cloud Run | 2 pessoas, cerca de 9 mil chamadas de 0,2 s, ou 1.800 vCPU-s; a cota grátis da conta de billing é de 180 mil vCPU-s e 2 milhões de chamadas | R$ 0 (fora da cota, cerca de US$ 0,04) |
| Neon | plano Free, 0,5 GB | R$ 0 |
| Secret Manager | 1 versão a mais; as 6 grátis já são do Charles OS e do AnnuraDesk | cerca de US$ 0,06 |
| Artifact Registry | 3 imagens de cerca de 150 MB, dentro dos 0,5 GB grátis | R$ 0 |
| GitHub Actions | repo público | R$ 0 |
| Resend | plano Free, 3.000 e-mails por mês e 100 por dia | R$ 0 |

Quem vigia:

- o relatório diário de custos do Charles OS no Slack, que lê o export de billing da conta `014A3E-63D448-0150D1` e agrupa por projeto (o `treino-app` entra sozinho);
- o orçamento do `budget-setup.sh`;
- Neon e Resend não têm alerta de gasto, mas no plano Free eles bloqueiam em vez de cobrar.
