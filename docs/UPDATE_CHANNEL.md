# Canal manual de atualização

Sem canal configurado, a aba Atualizações informa indisponibilidade. Nenhum servidor ou chave de produção é inventado. O build só aceita os dois campos juntos:

```powershell
$env:BARBER_FLOW_UPDATE_MANIFEST_URL = 'https://SEU-DOMINIO/manifest.json'
$env:BARBER_FLOW_UPDATE_PUBLIC_KEY = '<base64 de SPKI DER público EC P-256>'
./scripts/barber-flow.ps1 build
```

A chave de atualização é independente da licença e da assinatura Android. Nunca colocar sua chave privada em variáveis do build ou no APK. O proprietário fornece e protege o par de chaves e o canal HTTPS.

Formato do envelope JSON: somente `payload` e `signature`, ambos base64 padrão. Assinar os bytes UTF-8 exatos do payload usando SHA256withECDSA, assinatura ASN.1 DER (não JOSE). Payload:

```json
{"packageName":"com.barberflow.app","versionCode":2,"versionName":"0.2.0","issuedAt":0,"expiresAt":1,"downloadUrl":"https://SEU-DOMINIO/download/2","sha256":"<64 caracteres hexadecimais minúsculos do APK>"}
```

Substitua datas por Unix milissegundos reais; o exemplo não é aceito. Validade máxima31dias. Código de versão deve crescer. O download precisa usar HTTPS, mesmo host do manifesto, porta443/padrão, sem credenciais ou fragmento. O aplicativo rejeita pacote divergente, assinatura inválida, validade expirada/futura, tipos/campos inesperados e payload excessivo. Resposta HTTP limitada a16KiB, sem redirects, com timeouts; consulta não envia identificadores de conta ou clientes.

Com OpenSSL e Python disponíveis, depois de preparar `payload.json` e a chave privada do proprietário em caminho protegido, assine localmente (não executar com chave fictícia para publicar):

```bash
openssl dgst -sha256 -sign /caminho/protegido/update-private.pem -out signature.der payload.json
python -c "import base64,json,pathlib; p=pathlib.Path('payload.json').read_bytes(); s=pathlib.Path('signature.der').read_bytes(); pathlib.Path('manifest.json').write_text(json.dumps({'payload':base64.b64encode(p).decode(),'signature':base64.b64encode(s).decode()}),encoding='utf-8')"
```

Publicação não foi realizada nesta execução. Sirva o manifesto no endereço configurado somente após revisar versão, datas, hash e origem; mantenha TLS e chave protegidos. Hospedagem/IP e metadados de acesso são responsabilidade do operador e precisam constar da política de privacidade.

A interface mostra versão e hash autenticados, e abre o navegador apenas após toque. **Não baixa nem compara os bytes do APK com o hash**, nem controla redirects posteriores do navegador. O hash publicado serve para conferência externa. A segurança da instalação continua dependente da assinatura APK do proprietário e do Android: atualizações exigem identidade e assinatura compatíveis, conforme [documentação Android](https://developer.android.com/google/play/app-updates). Não há instalação silenciosa. Debug e release assinados com chaves diferentes não se atualizam mutuamente.

Testes locais usam chaves efêmeras e HTTPS substituído, sem servidor real. Validar canal publicado, navegador e atualização assinada em aparelho antes da distribuição comercial. Consulta usa relógio local; relógio alterado pode afetar validade, mas não elimina verificação de assinatura ou versão instalada.
