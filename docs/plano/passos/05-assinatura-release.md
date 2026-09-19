---
passo: 5
titulo: Assinatura de release e canal de atualização
arquitetura: github-spec-kit
estado: pendente
pedido: |
  Preparar a distribuição assinada seguindo `docs/RELEASE_SIGNING.md`,
  `docs/RELEASE_CHECKLIST.md` e `docs/UPDATE_CHANNEL.md` com o fluxo github-spec-kit: keystore
  de release criado e controlado por humano (nunca commitado), APK/AAB de release assinado e
  verificado com hash SHA-256 registrado, manifesto de atualização com chave pública de
  verificação, e o aplicativo nunca instalando atualização silenciosa. Definir com o dono o
  canal físico de distribuição do piloto (o app não vai à Play Store ainda; entrega atual é
  APK). Tratar o empacotamento de idiomas se a entrega futura em AAB for mantida (aviso
  AppBundleLocaleChanges). Documentar o passo a passo de assinatura de forma reproduzível.
  Concluído somente com artefato assinado, hash registrado e checklist preenchido; a
  distribuição pública em si permanece fora deste passo.
