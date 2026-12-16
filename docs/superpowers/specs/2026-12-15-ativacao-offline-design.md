# Ativação offline por código — venda única, sem servidor

Data: 15/12/2026. Status: aprovado pelo dono em 15/12/2026 e implementado.

## Intenção e o porquê

Decisão do dono (15/12/2026): o Barber Flow passa a ser **venda única**. Não tem mensalidade,
teste grátis nem servidor. Motivos que pesaram:

- O servidor de teste (Supabase `kkrrxcozhshhuspfllxi`) saiu do ar e está numa conta que o dono
  não sabe qual é. Depender de servidor significa conta para guardar, custo e pausa por
  inatividade.
- O app já guarda tudo que importa no celular (Room). O servidor só servia para conta,
  licença e cobrança.

A trava contra quem não pagou **continua**. Sem licença válida, o robô do WhatsApp fica
desligado, como hoje (`LicenseVerifier` + `automationAllowed`). O que muda é **de onde vem a
licença**: ela passa a ser um **código de ativação** que o dono gera no computador dele e manda
ao barbeiro.

## Fluxo de quem usa

1. O barbeiro instala o app e abre a aba **Ativação**. Lá aparece o **código do aparelho**:
   26 letras e números em grupos, mais um caractere de conferência (ex.:
   `7K3QM-9XD2P-...`), e um botão **Copiar**.
2. Ele paga o dono (Pix, fora do app) e manda o código do aparelho pelo WhatsApp.
3. O dono dá dois cliques em **Gerar código de ativação** no computador, cola o código do
   aparelho e recebe o **código de ativação**, que já fica copiado para colar no WhatsApp.
4. O barbeiro cola o código no campo da aba Ativação (botão **Colar**) e toca **Ativar**. O
   app confere o código na hora, sem internet, e o robô fica liberado para sempre naquele
   aparelho.

## Metas

- O app inteiro funciona sem nenhum servidor do Barber Flow, robô incluído, depois de ativado.
- A licença é vitalícia e presa a um aparelho. O código de um celular não funciona em outro.
- Reinstalar o app no mesmo celular não exige código novo.
- O dono gera códigos sozinho, sem terminal e sem servidor, em segundos.
- Nenhum comportamento já validado muda: conversa, moldura, templates, agenda, backup,
  simulador e saúde continuam byte a byte iguais (os testes de ouro existentes continuam verdes).

## Fora do escopo (não-metas)

- Cobrança automática, Mercado Pago, conta e login: saem do app.
- Teste grátis ou licença com prazo. Um código com validade dá para burlar atrasando o relógio
  do celular, e o dono não pediu. Se ele pedir depois, é um desenho à parte.
- Transferência automática de aparelho. Troca de celular ou restauração de fábrica = o dono
  gera um código novo (ele decide caso a caso).
- Canal de atualização (`UpdatePanel`): continua como está (não configurado). Não faz parte
  desta mudança.
- Onboarding guiado completo (requisito do dono de 19/09): só o passo de licença é ajustado
  aqui. O assistente completo é outro trabalho.

## Anti-metas (falha mesmo que "funcione")

- Liberar o robô sem código válido, por qualquer caminho: erro de leitura, arquivo apagado ou
  código de outro aparelho.
- A chave privada do dono entrar no repositório, no APK, num log ou numa conversa.
- Quebrar o texto das mensagens do WhatsApp já validado no aparelho.

## Abordagens consideradas

1. **Trocar a conta por ativação offline e remover o código de servidor** ← escolhida (decisão
   técnica minha; o dono deixou o "como" comigo). Um caminho só para a licença, e menos código
   morto.
2. **Manter o servidor dormente e acrescentar a ativação.** Mexe menos agora, mas deixa duas
   fontes de licença e telas de login sem uso. Mais superfície de defeito. Descartada.
3. **Tirar a trava e vender o APK sem licença.** O mais simples, mas qualquer comprador repassa
   o app de graça. Descartada.

## Decisões técnicas (minhas)

### Identidade do aparelho

- `deviceId` = UUID derivado de `SHA-256("barber-flow/device/v1|" + ANDROID_ID + "|" +
  packageName)`: os 16 primeiros bytes, com os bits de versão e variante ajustados.
- Desde o Android 8 (o `minSdk` é 26), o `ANDROID_ID` é único por chave de assinatura do app,
  usuário e aparelho. Ele sobrevive a reinstalação e muda em restauração de fábrica ou troca da
  chave de assinatura (doc oficial: `Settings.Secure#ANDROID_ID`). Não precisa de permissão.
- `businessId` = `deviceId`, ou seja, uma barbearia por aparelho. O `LicenseVerifier` continua
  exigindo os dois iguais aos do token, e o formato do token **não muda**.
- **Código do aparelho** = os 16 bytes do `deviceId` em Base32 Crockford (26 caracteres) mais
  1 caractere de conferência (mod 37). Aparece em grupos de 5 com hífen. A leitura ignora
  hífen, espaço e maiúscula/minúscula, e troca O→0 e I/L→1.
- Se o `ANDROID_ID` vier nulo ou vazio, a aba mostra um erro e não gera código. O robô fica
  travado.

### Código de ativação

- É o próprio token ES256 que o `LicenseVerifier` já aceita: `plan="lifetime"`,
  `status="active"`, `expiresAt=null`, `businessId=deviceId`, `licenseId` aleatório e `kid`
  novo da chave de venda.
- A leitura remove espaços e quebras de linha (o WhatsApp pode quebrar texto longo).
- O app **só aceita `plan=lifetime`** neste modo. Um token de teste ou mensal é recusado.
- `LicenseVerifier` não muda (contrato e testes intactos).

### Gate (`automationAllowed`)

- Novo `ActivationController`, no lugar do `AccountController`, com uma regra só: liberado se e
  somente se existe um código guardado, ele verifica com as chaves fixadas no APK e o
  `deviceId` deste aparelho, e o plano é `lifetime`. Sem âncora de tempo, porque a licença
  vitalícia não expira.
- Qualquer exceção (leitura, verificação, `ANDROID_ID` ausente) dá **travado** (fail-closed).
- Os consumidores atuais (`WhatsAppNotificationService`, `OperationalConversationsPanel`,
  `HealthPanel`, `OnboardingPanel`, diagnóstico) passam a ler do controlador novo. A semântica
  continua a mesma: um booleano `automationAllowed`, que trava o envio quando é falso, inclusive
  a re-checagem antes do despacho.

### Armazenamento

- O token fica em `noBackupFilesDir/activation.v1`, gravado atomicamente. O sigilo não é
  necessário: o token é público por natureza e preso ao aparelho, e a assinatura impede
  adulteração. O builder pode reaproveitar `AndroidAccountStorage` se ficar mais simples.
- **Migração:** na primeira abertura da versão nova, o arquivo antigo `account.v1` (sessão
  Supabase) é apagado e ignorado. Licença antiga do servidor não vale (o `deviceId` era do
  servidor). O celular do dono precisa de um código novo, e isso é esperado.

### O que sai do app

`CommercialApi`, `HttpsCommercialTransport`, `AccountController`, `AccountPanel` e
`AccountStorage` (se não for reaproveitado), o auto-refresh de licença em `AppStartup` (o
`rebindListener` **fica**), a rota LOGIN de `AppEntry`/`EntryPolicy` (o app abre direto na área
de trabalho), os campos `SUPABASE_URL`/`SUPABASE_PUBLIC_KEY` do BuildConfig e os testes que
cobrem só o que saiu. A aba "Conta" vira **"Ativação"** (mesma posição no menu). O texto do
Painel, da Saúde, de Conversas ("Licença pendente na aba Conta") e do passo 5 do Onboarding
passa a falar em Ativação.

A permissão `INTERNET` fica por enquanto, só por causa do canal de atualização (fora do escopo).

### Pasta `supabase/` e CI

O backend sai do repositório (o histórico do git guarda), junto com o job `backend` do CI e
`contracts/` se só o backend usar. Documentação que descreve conta/servidor (`ACCOUNT_SETUP`,
`BACKEND_SETUP` e afins) é marcada como arquivada ou removida. `README` e `PROXIMO-PASSO`
ganham o modelo novo.

### Ferramenta do dono (gerador de códigos)

- Novo módulo JVM `:license-tool` no mesmo projeto Gradle, sem dependência externa: só
  `java.security` e JSON montado à mão com campos fixos.
- Comandos: `nova-chave` (gera o par P-256 e grava a chave privada PKCS#8 **fora do repo**, em
  `%USERPROFILE%\Documents\BarberFlow-Licencas\`; imprime o `kid` e a chave pública para o
  build) e `gerar <código do aparelho>` (valida a conferência, assina e imprime o código de
  ativação).
- Para o dono: `Gerar-Codigo-de-Ativacao.bat` na raiz do repo (ou atalho), que usa o Java do
  Android Studio, pede o código do aparelho, mostra o código de ativação e copia para a área de
  transferência. Também anota uma linha num registro local (`registro.csv` na mesma pasta:
  data, código do aparelho, `licenseId`) para o controle do dono.
- **Prova cruzada:** o `android-app` usa `:license-tool` só em teste, e um teste unitário gera
  um código com a ferramenta e verifica com o `LicenseVerifier` + `ActivationController` reais.

### Chave pública no build (decisão minha, após a checagem do builder)

- A chave pública de venda vai **versionada no repositório**
  (`android-app/licensing-keys.json`: `kid` → SPKI base64), lida pelo Gradle e validada como
  hoje. Ela é pública por natureza. Assim nenhum build sai sem chave, que é o defeito já
  registrado em `docs/VALIDATION_2026-09-19.md`, quando o `.env` vazio trava o robô em silêncio.
  O build falha se o arquivo estiver vazio ou inválido.
- A variável `BARBER_FLOW_LICENSE_KEYS_JSON` deixa de existir.
- O `kid` antigo de teste (`bf-teste-2026-09-a`) **sai da lista de confiança**: a chave privada
  dele está no `.env.backend` e na conta Supabase perdida.
- A lista de `kid`s confiáveis só cresce (se um dia houver troca de chave, a antiga continua
  aceita para os clientes que já ativaram).

### Segredos: chave de venda e keystore de release

Os dois têm o mesmo raio de dano. **Perdeu = não emite mais código e precisa de APK novo para
todo cliente.** **Vazou = qualquer um emite código.**

- **Chave de venda:** `nova-chave` gera o par P-256 no PC do dono e grava a privada em
  `%USERPROFILE%\Documents\BarberFlow-Licencas\chave-venda.pk8` sem nunca mostrá-la na tela,
  em log ou na conversa. Ela se recusa a sobrescrever uma chave existente.
- **Keystore de release:** um script cria o keystore de release na mesma pasta, com senha
  aleatória gerada e gravada num arquivo ao lado (`keystore.properties`), sem exibir. O build
  release lê o caminho dessa pasta por variável de ambiente (`BARBER_FLOW_RELEASE_DIR`). Sem
  ela, o release não assina e o debug continua igual. Esta entrega cria o keystore e prova
  `assembleRelease` assinado.
- **Backup (passo do dono, com receita guiada):** copiar a pasta `BarberFlow-Licencas` inteira
  para um pen drive guardado fora do computador. A ferramenta avisa isso ao terminar o
  `nova-chave`.
- **Celular de teste do dono:** continua no APK **debug** assinado com o keystore debug original
  (`C:/Users/Gabriel/.android/debug.keystore`, fixado por init script, conforme o
  `PROXIMO-PASSO`). Se outro keystore debug assinar, o `ANDROID_ID` muda e o `install -r`
  falha. Nada é desinstalado.

### Reinstalação (decisão minha)

Reinstalar no mesmo celular mantém o **mesmo** código do aparelho, então **o mesmo código de
ativação volta a funcionar**. O app não lembra sozinho, porque `noBackupFilesDir` é apagado na
desinstalação e manter dado fora disso abriria superfície. Por isso:
- a aba Ativação diz "guarde este código"; e
- o `registro.csv` do dono guarda também o **código de ativação emitido**, para ele reenviar
  sem gerar outro.

## Verificação

- Testes JVM novos: código do aparelho (ida e volta, conferência, erro de digitação), gate
  (sem código, código de outro aparelho, plano errado, kid desconhecido, arquivo corrompido,
  `ANDROID_ID` ausente = tudo travado; código certo = liberado e continua liberado depois de
  "reiniciar"), migração do `account.v1`, ida e volta ferramenta → app.
- A suíte inteira atual continua verde, menos os testes do código removido, que são removidos
  junto. Lint e `assembleDebug` aprovados.
- `assembleRelease` assinado com o keystore de release, e `apksigner verify` aprovado.
- Emulador: ativar com um código gerado pela ferramenta e conferir que Conversas libera a
  ativação do robô. Com um código de outro aparelho, o app recusa.
- Depois: no celular do dono (APK debug, `install -r`), gerar o código e testar a moldura no
  WhatsApp real (o passo 3 pendente).

## O que fica para o builder

Os nomes de classes e arquivos, se `ActivationStore` reaproveita o storage atual, o layout
exato da aba Ativação (seguindo o estilo das abas existentes), a ordem de remoção dos arquivos
e como dividir os commits.
