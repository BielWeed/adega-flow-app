# Checklist de release 1.0.0

## Código e qualidade

- [ ] Branch limpa; versão e changelog conferidos.
- [ ] Build, testes, lint, migrations, RLS e detecção de segredos verdes.
- [ ] Concorrência, outbox, replay, redaction e restauração testados.
- [ ] Dependências/licenças revisadas; achados críticos/altos corrigidos.

## Produto

- [ ] Onboarding, permissões, agenda, atendimento humano, exportação e exclusão verificados.
- [ ] Trial/licença testados com relógio, offline, expiração, troca e revogação.
- [ ] Modo demonstração identificado; nenhum botão principal inoperante.
- [ ] Teste físico do plano aprovado em dispositivos-alvo.

## Backend/pagamento

- [ ] Projeto de produção, RLS e URLs corretos; segredos somente no servidor.
- [ ] Mercado Pago sandbox aprovado; produção configurada e webhook autenticado.
- [ ] Política de retenção, alertas e reconciliação definidos.

## Distribuição

- [ ] Keystore de produção criado e guardado fora do repositório; backup e responsáveis definidos.
- [ ] APK release assinado, `apksigner verify` aprovado e SHA-256 publicado por canal confiável.
- [ ] Instalação/atualização manual testada sem perda de dados; rollback documentado.
- [ ] Privacidade e termos revisados juridicamente e aceitos no onboarding.

Não publicar, cobrar ou contatar clientes sem autorização explícita.

## Leitura deste checklist na entrega local

As caixas acima representam **release comercial 1.0.0**, não a compilação debug. Componentes locais têm testes registrados em `VALIDATION_2026-09-16.md`; nenhuma caixa de aparelho, serviço hospedado, pagamento real, assinatura ou revisão jurídica pode ser presumida a partir desses testes. Passos para assinatura controlada: `RELEASE_SIGNING.md`. A versão de desenvolvimento atual fica definida em `android-app/build.gradle.kts` (`versionName` / `versionCode`) e permanece abaixo de `1.0.0` até conclusão dos portões externos.
