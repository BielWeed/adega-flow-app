# Entrega de menus e editor — 0.2.0 debug

Base: commit 72bcc38. APK: versionCode 2, versionName 0.2.0.
Escopo: implementação aprovada em NUMBERED_MESSAGES_PLAN.md. Evolution/Baileys continuam adiados.

## Implementado

- Menu inicial e listas de serviços, profissionais e agendamentos numerados; respostas sem IDs internos e datas DD/MM/AAAA.
- Snapshots persistentes das escolhas, com verificação de identidade, propriedade, situação e alterações antes da confirmação. Snapshot ausente/corrompido exige nova escolha, sem alterar a reserva.
- Quatorze textos personalizáveis por etapa, com contexto validado, etiquetas visuais por toque/arraste, remoção integral, prévia fictícia, salvar e restaurar por mensagem.
- Instruções e informações indispensáveis permanecem no motor; texto antigo personalizado é preservado literalmente até substituição explícita. Modelos novos são resolvidos antes da gravação na outbox.
- Room8→9 aditivo, exportação das tabelas novas e restauração com a política anterior de limpar configuração/conversas e pausar automação.
- Versão debug incrementada para identificar esta atualização. Nenhuma dependência nova, deploy ou mudança no transporte WhatsApp.

## Evidência automatizada

Comando executado com JAVA_HOME do Android Studio e as três variáveis públicas do projeto de teste:

```powershell
./gradlew.bat --no-daemon --max-workers=1 :android-app:testDebugUnitTest :android-app:lintDebug :android-app:assembleDebug
```

Resultado: **BUILD SUCCESSFUL in 2m 25s**, 269 testes, zero falhas/erros/ignorados. Lint passou: zero erros, 11 avisos preexistentes e uma informação. APK gerado.

Histórico de regressões verificado: menus e codec primeiro falharam por ausência de comportamento; proteção contra snapshot ausente falhou antes da correção; preservação de texto legado e cálculo de arraste em editor recortado também falharam antes de passar. Uma expectativa antiga de versão8 do backup foi atualizada para9, preservando as demais assertivas de histórico/restauração.

Logs locais do coordenador em `../../work/`: messages-features-red.log, messages-snapshot-red.log, messages-legacy-red.log, messages-full-validation.log, messages-final-validation.log e messages-secrets.log. São evidências de desenvolvimento, não resultados físicos do WhatsApp.

`git diff --cached --check` passou. Gitleaks sobre o diff preparado: **no leaks found**. Revisão independente não deixou achados abertos após as correções de arraste e compatibilidade dos textos antigos.

`bash scripts/check.sh` foi executado: Android passou, mas o script completo parou no Supabase local com conexão recusada em 127.0.0.1:54322. Não declarar esse comando integralmente aprovado. Nenhum arquivo SQL/backend foi alterado neste incremento; não há nova alegação de validação backend.

## Correção posterior

O usuário encontrou crash ao abrir Configurações na versão 0.2.0. A causa foi reproduzida no Android e corrigida na 0.2.1; consulte [registro da correção](MESSAGES_CRASH_FIX_2026-09-16.md). Os resultados abaixo são históricos e não comprovavam a abertura do editor.

## APK instalado

Artefato entregue: `../BarberFlow-0.2.0-menus-debug.apk`.

SHA-256:
`FF42682D3370DC5670FD4B458DB391DF3A33207AF5D10FB9DCE470E80B85577F`

- `apksigner verify` passou.
- Instalação por `adb install -r` retornou **Success**, sem desinstalar nem limpar dados.
- Package Manager informou versionCode2/versionName0.2.0.
- O APK instalado foi lido de volta e seu SHA-256 corresponde exatamente ao artefato acima.
- Preservação de agenda, sessão, preferências e outbox na migração foi testada automaticamente. Conferência dos dados pela interface no aparelho ainda faz parte do roteiro físico.

## Limites físicos desta entrega

O aplicativo atualizado abriu no aparelho; a tela Painel e a hierarquia de UI foram observadas, com serviço de notificações conectado. O Android recusou injeção de gestos por ADB (`INJECT_EVENTS`), portanto não foi possível operar o editor automaticamente. Nenhuma permissão foi alterada ou contornada. O proprietário foi orientado a abrir Configurações e conferir a inserção da etiqueta manualmente.

Toque, arraste, teclado, remoção e persistência reais, assim como a repetição dos fluxos numerados pelo WhatsApp, ainda não foram declarados aprovados por testes unitários. A inspeção da tela inicial não substitui esses testes. Nenhuma mensagem externa foi enviada por ferramenta.

Os testes anteriores relatados pelo proprietário — licença, reserva, cancelamento e reagendamento — continuam sendo evidência da versão anterior; não substituem a validação física deste incremento. Roteiro em MESSAGES_USER_GUIDE.md.

## Equipe e continuidade

- numbered_menus: motor, snapshots e testes de fluxo.
- message_editor: modelos, editor visual e testes de codec/geometria.
- messages_review: revisão somente leitura e conferência de logs.
- messages_delivery_audit: conferência de escopo/evidência.
- Coordenador: migração, backup, renderização integrada, comandos de validação, APK e instalação.

Esta entrega não encerra a preparação comercial: permanecem Mercado Pago sandbox, matriz física completa, assinatura de release, revisão jurídica e piloto. O próximo passo é conferir o editor e o atendimento numerado no aparelho já atualizado.
