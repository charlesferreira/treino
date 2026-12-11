# Play Console: o que muda com a conta e a sincronização

A versão 0.4 (versionCode 4) do Android tem login e manda dados para o servidor. Antes de subir o AAB dela, a ficha na Play precisa mudar nestes pontos, nesta ordem. `PUBLIC_URL` é a URL do serviço no Cloud Run (`https://treino-api-….run.app`).

## 1. Política de privacidade

Publicar a nova `public/privacidade.html` (push na `main` publica no GitHub Pages) antes de enviar a versão. A URL da política na Play continua a mesma.

## 2. Segurança dos dados (Conteúdo do app > Segurança dos dados)

**Coleta e compartilhamento**

- O app coleta ou compartilha algum dos tipos de dados do usuário? **Sim**.
- Todos os dados coletados são criptografados em trânsito? **Sim** (só HTTPS; o build release recusa HTTP).
- Você oferece uma forma de os usuários solicitarem a exclusão dos dados? **Sim**.

**Contas**

- O app permite criar conta? **Sim**, com "OAuth" (Google) e "Nome de usuário e outra autenticação" (código por e-mail).
- Link de exclusão de conta: `PUBLIC_URL/account/delete`. Ele abre o login do Treino e depois o botão de apagar. No app: Perfil, Apagar conta.
- Excluir só parte dos dados sem apagar a conta: **Sim** (o app apaga séries, dias e treinos, e isso sincroniza).

**Tipos de dados** (todos: coletados, não compartilhados, não efêmeros, opcionais porque só existem com login)

| Tipo na Play | Por quê | Finalidade |
|---|---|---|
| Informações pessoais > Endereço de e-mail | login e conta | Funcionalidade do app, Gerenciamento da conta |
| Informações pessoais > Nome | o nome que a conta Google informa | Gerenciamento da conta |
| Saúde e fitness > Informações de condicionamento físico | treinos, séries, cargas, tempos | Funcionalidade do app |

Não marcar como compartilhamento: Google Cloud, Neon e Resend são prestadores de serviço, e o Claude só recebe dados quando a própria pessoa conecta e pede (transferência iniciada pelo usuário). O IP dos registros de acesso não entra como "Local aproximado" porque não é usado para localizar ninguém.

## 3. Clientes OAuth Android (Google Cloud, projeto `treino-app`)

APIs e serviços > Credenciais > Criar credenciais > ID do cliente OAuth > Android, pacote `dev.charlesferreira.treino`:

| Cliente | SHA-1 | Para |
|---|---|---|
| Treino Android (Play) | Play Console > Treino > Testar e lançar > Integridade do app > Assinatura do app > "Certificado da chave de assinatura do app" | o app instalado pela Play |
| Treino Android (upload) | `81:A5:EE:06:14:D0:BA:69:17:C4:AB:C6:37:B0:D8:D8:8C:82:88:C2` (`treino-release.jks`) | o APK release instalado por `adb` |
| Treino Android (debug), opcional | `26:7D:00:D3:B8:7A:35:B3:38:88:5F:3A:5E:C2:DF:CF:AC:5A:C1:2F` (`~/.android/debug.keystore` deste Mac) | testar o Google no emulador |

O app não usa o id desses clientes Android: ele pede o token com o id do cliente **Web** (`GOOGLE_WEB_CLIENT_ID`). Os clientes Android só precisam existir para o Google aceitar a assinatura do APK.

## 4. Build da versão

Em `android/local.properties` (fora do git):

```properties
treino.apiBaseUrl=https://treino-api-….run.app
treino.googleWebClientId=<id do cliente Web>.apps.googleusercontent.com
```

Sem essas linhas o app builda e funciona sem conta; a tela Entrar avisa que o servidor não está configurado e esconde o Google.

## 5. Notas da versão

"Agora dá para entrar com Google ou e-mail e sincronizar os treinos entre celulares."
