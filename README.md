# Adega Flow

**Retomada local:** esta cópia foi isolada do projeto Agente ZCode, preservando a origem. Agenda, catálogo, expediente, bloqueios, backup e simulador usam Room. A integração operacional conecta o motor às notificações por vínculo explícito, consentimento e ativação offline válida; seu funcionamento no WhatsApp continua **PENDING_PHYSICAL_VALIDATION**. O produto opera em modelo de venda única sem servidor, com ativação vitalícia por código gerado localmente pelo dono. Consulte `docs/RESUMPTION_PLAN.md`, `docs/VALIDATION_2026-09-16.md` e `docs/superpowers/specs/2026-12-15-ativacao-offline-design.md`.

Adega Flow is an offline-first Android application built on the Barber Flow codebase and being transformed into an order bot for liquor stores and drink delivery (adega/disque bebida) through WhatsApp Business notification replies (Phase 0 establishes its own identity; internally it still runs the scheduling flow until Phase 5). All business data remains local, and licensing uses one-time offline activation codes bound to the device—no backend server is required.

> **Project status:** under active development. Real WhatsApp notification behavior, battery-management scenarios, and release signing require the external validations listed in the project documentation. No production credentials or private signing keys are included.

## Repository map

| Path | Purpose |
| --- | --- |
| `android-app/` | Kotlin/Compose application, local persistence, conversation engine, and messaging adapters |
| `licensing-core/` | Shared JVM module for deterministic device IDs and Crockford Base32 device codes |
| `license-tool/` | Owner-side JVM CLI to generate signing keys and issue offline ES256 activation codes |
| `contracts/` | Signed license token JSON schema (`license-claims.schema.json`) |
| `docs/` | Product, architecture, decisions, physical tests, release, and support guidance |
| `scripts/` | Repeatable Linux/macOS shell commands and a Windows PowerShell entry point |
| `.github/workflows/` | CI build, tests, lint, APK artifacts, and secret scanning |

## Prerequisites

- JDK 17 (the supported Android build runtime)
- Android SDK matching the compile SDK declared by `android-app`
- Git; use the checked-in Gradle wrapper when available
- Optional: ADB and an authorized physical Android device

On Linux/macOS, inspect the environment with:

```bash
./scripts/check-prerequisites.sh
./scripts/setup-local.sh
```

On Windows PowerShell:

```powershell
.\scripts\barber-flow.ps1 prerequisites
.\scripts\barber-flow.ps1 setup
```

`setup-local.sh`/`setup` copies `.env.example` to the ignored `.env` file without overwriting an existing file. Empty external configuration must not prevent local Android builds or domain tests.

## Build and verification

```bash
./scripts/build.sh                 # assemble debug
./scripts/test.sh                  # Android unit tests
./scripts/lint.sh                  # Android lint
./scripts/check.sh                 # tests + lint + debug build
./scripts/generate-debug-apk.sh    # build and print APK path
./scripts/clean.sh                 # remove generated build/report outputs only
```

PowerShell `.\scripts\barber-flow.ps1 check` and Bash `./scripts/check.sh` run Android unit tests, lint, and debug build. CI runs the JVM licensing tests (`:licensing-core:test` and `:license-tool:test`), Android checks (`./scripts/check.sh`), and secret scanning, uploading reports and debug APKs; remote CI execution has not been demonstrated in this local checkout.

## Install and physically validate

With exactly one authorized device visible in `adb devices`:

```bash
./scripts/install-debug-apk.sh
```

Then follow [`docs/PHYSICAL_TEST_PLAN.md`](docs/PHYSICAL_TEST_PLAN.md). Grant notification access explicitly in Android settings. Do not enable hidden permissions or infer that WhatsApp Business behavior passed from emulator/unit results.

## One-time offline licensing (no server)

Adega Flow is distributed as a **one-time purchase with offline activation**. There is no backend server, user login/account, trial period, or payment gateway integration.

1. The barbershop installs the app and opens the **Ativação** tab to copy its **device code** (derived from `ANDROID_ID` and `packageName` in Crockford Base32 plus a check character).
2. After payment outside the app (for example, via Pix), the owner runs `Gerar-Codigo-Adega-Flow.bat` on Windows, pastes the customer's device code, and gets a signed ES256 lifetime **activation code** (copied automatically to the clipboard and logged in `%USERPROFILE%\Documents\AdegaFlow-Licencas\registro.csv`).
3. The barbershop pastes the activation code in the **Ativação** tab and taps **Ativar**. The app verifies the signature offline against the public key committed in `android-app/licensing-keys.json` and unlocks WhatsApp automation permanently for that device. Reinstalling on the same device keeps the same device code, so the same activation code remains valid.

Without a valid `lifetime` activation code for the current device, WhatsApp automation remains locked (fail-closed) while local scheduling, catalog, simulator, and backup/export remain usable. The **Conversas** tab connects notification events to the scheduling engine only with explicit client binding, consent, and a valid activation. The technical notification test remains separate; neither mode has physical WhatsApp validation yet.

The owner's private signing key (`chave-venda.pk8`) and release keystore live exclusively outside the repository in `%USERPROFILE%\Documents\AdegaFlow-Licencas\` (backed up offline by the owner) and must never enter the repository, Gradle resources, logs, or an APK.

## Environment variables

Review `.env.example` for the remaining optional environment variables (all left empty by default):

- `JAVA_HOME`, `ANDROID_HOME`: local JDK 17 and Android SDK paths.
- `ADEGA_FLOW_UPDATE_MANIFEST_URL`, `ADEGA_FLOW_UPDATE_PUBLIC_KEY`: optional manual update channel (`docs/UPDATE_CHANNEL.md`).
- `ADEGA_FLOW_RELEASE_DIR`: optional path to the owner's local release keystore directory (`keystore.properties`) used for signed release builds (the release build refuses any `BarberFlow-Licencas` directory).

No server URLs, backend secrets, or payment credentials are used by this project.

## Safety and product scope

- Adega Flow responds only through user-consented Android notification access; it does not send campaigns or spam.
- `RemoteInput` is the primary reply path. Accessibility is not a fallback hidden from users and must remain isolated and optional if ever introduced.
- Local diagnostics redact phone numbers, message content, and tokens.
- Scheduling, services, professionals, availability, customers, and conversation state remain usable offline.
- Consult [`docs/ARCHITECTURE.md`](docs/ARCHITECTURE.md), [`docs/DEFINITION_OF_DONE.md`](docs/DEFINITION_OF_DONE.md), and [`docs/RELEASE_CHECKLIST.md`](docs/RELEASE_CHECKLIST.md) before declaring a release ready.

## Release boundary

Debug APKs are generated artifacts and are not committed. A distributable release additionally requires a human-controlled keystore (via `ADEGA_FLOW_RELEASE_DIR`), the production public licensing key in `android-app/licensing-keys.json`, legal review of privacy/terms, and real-device validation. The application never installs updates silently.
