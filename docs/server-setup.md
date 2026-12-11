# O que falta para o Treino sincronizar de verdade

Estado em 11 dez 2026: o código está pronto e testado na branch `feat/server-sync-mcp` (worktree
`.claude/worktrees/feat-server-sync-mcp`, commits `af71589` e `d0ac993`, **sem push**). **Nada abaixo foi
feito ainda**: não existe projeto no Google Cloud, banco no Neon, domínio na Resend, nem mudança na Play.

Já verificado: 138 testes JVM e 28 do servidor passando; no emulador, contra o servidor local, login por
código, 506 linhas subindo, série chegando ao servidor, `choose_workout` pelo MCP mudando o Hoje, Sair,
entrar de novo sem duplicar e Apagar conta. Não testado: o APK release assinado num aparelho (só fala HTTPS).

Detalhes de cada serviço em [server/README.md](../server/README.md); a Play em
[play-console-sync.md](play-console-sync.md). `PUBLIC_URL` é a URL do Cloud Run (`https://treino-api-….run.app`).

## Passos, nesta ordem

- [ ] 0. Subir a branch: `git push -u origin feat/server-sync-mcp` (de dentro do worktree).
- [ ] 1. **Neon**: projeto `treino` na região `aws-sa-east-1`, plano Free. Rodar as migrações com a URL
  direta do dono (`DATABASE_OWNER_URL=... npm run db:migrate`, em `server/`). Criar o papel do servidor:
  `create role treino_server login password '<senha gerada>' in role treino_app;`
- [ ] 2. **Google Cloud** (conta `charles@annura.dev`): `server/scripts/gcp-bootstrap.sh` e os três `gh`
  que ele imprime no fim; depois `server/scripts/budget-setup.sh`.
- [ ] 3. **Tela de consentimento OAuth**: Externa, em teste, com os dois e-mails como testadores.
- [ ] 4. **Cliente OAuth Web**: o id dele é o `GOOGLE_WEB_CLIENT_ID`. A origem autorizada é a URL do Cloud
  Run, que só existe depois do primeiro deploy (passo 9): voltar aqui para preencher.
- [ ] 5. **Três clientes OAuth Android**, pacote `dev.charlesferreira.treino`:
  - assinatura da Play: SHA-1 em Play Console > Integridade do app > Assinatura do app;
  - chave de upload: `81:A5:EE:06:14:D0:BA:69:17:C4:AB:C6:37:B0:D8:D8:8C:82:88:C2`;
  - debug (opcional, Google no emulador): `26:7D:00:D3:B8:7A:35:B3:38:88:5F:3A:5E:C2:DF:CF:AC:5A:C1:2F`.
- [ ] 6. **Resend**: domínio `charlesferreira.dev` com os registros de DNS que ela mostrar (SPF, DKIM, MX);
  API key só de envio, só nesse domínio.
- [ ] 7. **Segredos**, um de cada vez com o valor na área de transferência:
  ```bash
  pbpaste | server/scripts/secret-set.sh DATABASE_URL
  pbpaste | server/scripts/secret-set.sh RESEND_API_KEY
  pbpaste | server/scripts/secret-set.sh GOOGLE_WEB_CLIENT_ID
  openssl rand -base64 32 | tr -d '\n' | tee /dev/stderr | server/scripts/secret-set.sh CONNECTOR_CLIENT_SECRET
  ```
  `DATABASE_URL` é a URL **pooled** do `treino_server`. Guardar o `CONNECTOR_CLIENT_SECRET` (passo 10).
- [ ] 8. **E-mails autorizados** (em `server/`):
  `DATABASE_OWNER_URL='<url direta do dono>' npm run allow -- <email>`, um para cada pessoa.
- [ ] 9. **Repo e deploy**: `gh secret set DATABASE_OWNER_URL --repo charlesferreira/treino`; merge na
  `main` (faz o deploy do servidor e publica a política nova no GitHub Pages); depois
  `gh variable set PUBLIC_URL --repo charlesferreira/treino --body https://treino-api-….run.app` e rodar o
  deploy de novo.
- [ ] 10. **Conector no Claude**: URL `PUBLIC_URL/mcp`, Client ID `treino`, Client Secret o
  `CONNECTOR_CLIENT_SECRET`.
- [ ] 11. **Build do app**: em `android/local.properties`
  ```properties
  treino.apiBaseUrl=https://treino-api-….run.app
  treino.googleWebClientId=<cliente Web>.apps.googleusercontent.com
  ```
  e gerar a 0.4 (versionCode 4) assinada. Testar no S23 antes de subir: entrar, registrar uma série,
  ver no servidor.
- [ ] 12. **Play Console** ([play-console-sync.md](play-console-sync.md)): Segurança dos dados (e-mail,
  nome e informações de condicionamento físico; opcionais, não compartilhados, cifrados em trânsito);
  contas com OAuth e código por e-mail; link de exclusão `PUBLIC_URL/account/delete`; notas da versão.

## Em aberto

- O app não tem análise de uso de produto (a regra é PostHog desde o primeiro uso real). Para duas
  pessoas pode esperar; decidir antes de abrir para mais gente.
