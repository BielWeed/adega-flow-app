# Correção de crash — 0.2.1

A versão 0.2.0 encerrava o aplicativo ao inicializar os modelos de mensagem em Configurações. O log real do Android mostrou PatternSyntaxException em MessageTemplates: as chaves finais da expressão regular não estavam escapadas. A JVM dos testes locais aceitava a expressão; o Android ICU do aparelho recusava.

Correção: escapar explicitamente ambas as chaves finais, preservando os tokens aceitos. Nenhuma alteração de banco, autenticação ou transporte.

## Evidência

- Teste instrumentado MessageTemplatesAndroidTest reproduziu ExceptionInInitializerError no Android 16 antes da correção (RED).
- O mesmo teste passou após a correção (GREEN): inicialização dos 14 modelos, renderização, validação de tags e codec.
- 269 testes JVM: zero falhas/erros. Lint: zero erros, 11 avisos. APK debug compilado.
- Comando: `./gradlew.bat --no-daemon --max-workers=1 :android-app:testDebugUnitTest :android-app:lintDebug :android-app:assembleDebug :android-app:connectedDebugAndroidTest -Pandroid.testInstrumentationRunnerArguments.class=com.barberflow.app.MessageTemplatesAndroidTest`.
- Revisão independente: sem achados abertos.
- `scripts/check.sh`: testes Android passaram; etapa Supabase local não passou porque 127.0.0.1:54322 está indisponível. Não houve mudança backend.

## Artefato

`../BarberFlow-0.2.1-menus-fix-debug.apk`, versionCode 3.

SHA-256: `0FE0986D94EFF0524BBF6A205974B7225703D3ED1B8A1925B8E5A5058794881E`.

Assinatura debug verificada; instalação `adb install -r` retornou Success, sem limpeza de dados. Package Manager confirmou 0.2.1/código 3.

O teste no aparelho verifica a causa do crash; não substitui a conferência manual de toda a tela, toque, arraste e persistência das mensagens. Esses passos continuam pendentes. A versão 0.2.0 é substituída por esta correção.
