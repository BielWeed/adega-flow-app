# Assinatura controlada pelo proprietário

O APK entregue nesta execução é **debug**, não release comercial. Nenhuma chave de produção foi criada, solicitada ao backend ou incluída no projeto. Não distribua debug como versão1.0.0vendável; complete RELEASE_CHECKLIST.md, testes físicos/sandbox e revisão jurídica primeiro.

O proprietário deve fornecer um keystore de assinatura e alias, guardar cópia protegida fora do repositório e controlar suas senhas. Se ainda não existir, crie-o interativamente em ambiente próprio com `keytool`, seguindo a [orientação oficial de assinatura](https://developer.android.com/studio/publish/app-signing). Não colar senhas ou chaves privadas no chat, no Gradle ou no `.env` versionado.

Antes de preparar o release, revise `versionCode`/`versionName` em `android-app/build.gradle.kts`; o código deve ser maior que o da versão já instalada. Configure somente campos públicos de conta/licença e atualização, conforme ACCOUNT_SETUP.md e UPDATE_CHANNEL.md. A configuração comercial vazia produz aplicativo local sem automação licenciada.

Na raiz do projeto, PowerShell, com JDK e SDK configurados:

```powershell
./gradlew.bat :android-app:testDebugUnitTest :android-app:lintDebug :android-app:assembleRelease
$sdkTools = Join-Path $env:ANDROID_HOME 'build-tools/34.0.0'
$ownerKeystore = 'C:/CAMINHO-PROTEGIDO/barber-flow-release.jks'
$ownerAlias = 'ALIAS-DO-PROPRIETARIO'
& "$sdkTools/zipalign.exe" -p -f 4 android-app/build/outputs/apk/release/android-app-release-unsigned.apk android-app/build/outputs/apk/release/barber-flow-aligned.apk
& "$sdkTools/apksigner.bat" sign --ks $ownerKeystore --ks-key-alias $ownerAlias --out android-app/build/outputs/apk/release/barber-flow-release.apk android-app/build/outputs/apk/release/barber-flow-aligned.apk
& "$sdkTools/apksigner.bat" verify --verbose --print-certs android-app/build/outputs/apk/release/barber-flow-release.apk
Get-FileHash android-app/build/outputs/apk/release/barber-flow-release.apk -Algorithm SHA256
```

Substitua os caminhos/alias; `apksigner` solicita a senha interativamente. Use a versão de Build Tools instalada caso diferente. **Estes comandos de assinatura não foram executados com chave de produção.** A saída `verify` e o hash devem ser arquivados pelo responsável antes de publicar.

Teste atualização de release anterior assinado pela mesma identidade, preservando dados e migrações. Debug usa outra chave; não se deve apagar uma instalação com dados sem exportar e testar restauração. Android pode rejeitar troca de certificado ou downgrade. Migração de dados não é revertida ao instalar APK antigo; suporte deve conservar backup exportado e orientar recuperação, sem apagar banco automaticamente.

Publicação, canal de atualização e cobrança continuam exigindo autorização do proprietário e validações externas; nenhum desses passos foi executado aqui.
