# Barber Flow

**Retomada local:** esta cópia foi isolada do projeto Agente ZCode, preservando a origem. Agenda, catálogo, expediente, bloqueios, backup e simulador usam Room. A integração operacional conecta o motor às notificações por vínculo explícito, consentimento e licença; seu funcionamento no WhatsApp continua **PENDING_PHYSICAL_VALIDATION**. Conta, trial, licença assinada, checkout e transferência de aparelho têm implementação e testes locais, ainda sem validação hospedada/sandbox. Consulte `docs/RESUMPTION_PLAN.md` e `docs/VALIDATION_2026-09-16.md`.

Barber Flow is an offline-first Android application for deterministic barbershop scheduling through WhatsApp Business notification replies. Business scheduling data remains local; the minimal Supabase backend is reserved for authentication, licensing, devices, subscriptions, and payment events.

> **Project status:** under active development. Real WhatsApp notification behavior, battery-management scenarios, release signing, and production payment flows require the external validations listed in the project documentation. No production credentials are included.

## Repository map

| Path | Purpose |
| --- | --- |
| `android-app/` | Kotlin/Compose application, local persistence, conversation engine, and messaging adapters |
| `supabase/` | PostgreSQL migrations, RLS policies, Edge Functions, and database tests |
| `contracts/` | Cross-boundary schemas and fixtures |
| `docs/` | Product, architecture, decisions, physical tests, release, and support guidance |
| `scripts/` | Repeatable Linux/macOS shell commands and a Windows PowerShell entry point |
| `.github/workflows/` | CI build, tests, lint, APK artifacts, and secret scanning |

## Prerequisites

- JDK 17 (the supported Android build runtime)
- Android SDK matching the compile SDK declared by `android-app`
- Git; use the checked-in Gradle wrapper when available
- Optional: ADB and an authorized physical Android device
- Optional backend development: Docker and the Supabase CLI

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
./scripts/test.sh                  # Android unit tests; DB tests when CLI is available
./scripts/lint.sh                  # Android lint
./scripts/check.sh                 # tests + lint + debug build
./scripts/generate-debug-apk.sh    # build and print APK path
./scripts/clean.sh                 # remove generated build/report outputs only
```

PowerShell `.\scripts\barber-flow.ps1 check` runs Android unit tests, lint and debug build. Bash `check.sh` also invokes Supabase database tests when its CLI is installed: it fails when the local stack is unavailable. The isolated PostgreSQL runner below is separate evidence, not a substitute claim that the full Supabase stack passed. CI has separate backend and Android jobs and uploads reports/APKs; remote CI execution has not been demonstrated in this local checkout.

## Install and physically validate

With exactly one authorized device visible in `adb devices`:

```bash
./scripts/install-debug-apk.sh
```

Then follow [`docs/PHYSICAL_TEST_PLAN.md`](docs/PHYSICAL_TEST_PLAN.md). Grant notification access explicitly in Android settings. Do not enable hidden permissions or infer that WhatsApp Business behavior passed from emulator/unit results.

## Local backend

Install Docker and the Supabase CLI, then run:

```bash
./scripts/supabase-start.sh
./scripts/supabase-migrate.sh   # destructive: resets only the local Supabase database
supabase test db
```

The reset command is intentionally local. Review `.env.example` for variable names. `SUPABASE_SERVICE_ROLE_KEY`, payment credentials, webhook secrets, and the license private signing key belong only in a protected backend environment—never in Gradle resources or an APK. The app may contain only the public/anonymous Supabase configuration and license verification public key, backed by RLS.

## Mercado Pago and licensing

The Android **Conta** tab implements authentication, signed-cache flows, device transfer and recovery of an existing ready checkout. See [`docs/ACCOUNT_SETUP.md`](docs/ACCOUNT_SETUP.md) for public build configuration and integration limits. Empty configuration preserves local use. The **Conversas** tab connects notification events to the scheduling engine only with explicit client binding, consent and a valid license. The technical notification test remains separate; neither mode has physical WhatsApp validation yet.

Production and sandbox integration require externally issued credentials. Configure Edge Function secrets according to the backend documentation rather than committing an `.env`. Webhook processing must validate authenticity, be idempotent, and reconcile out-of-order events. A seven-day trial begins on actual business activation; license expiry pauses automation without deleting local business data or blocking export.

## Safety and product scope

- Barber Flow responds only through user-consented Android notification access; it does not send campaigns or spam.
- `RemoteInput` is the primary reply path. Accessibility is not a fallback hidden from users and must remain isolated and optional if ever introduced.
- Local diagnostics redact phone numbers, message content, and tokens.
- Scheduling, services, professionals, availability, customers, and conversation state remain usable offline.
- Consult [`docs/ARCHITECTURE.md`](docs/ARCHITECTURE.md), [`docs/DEFINITION_OF_DONE.md`](docs/DEFINITION_OF_DONE.md), and [`docs/RELEASE_CHECKLIST.md`](docs/RELEASE_CHECKLIST.md) before declaring a release ready.

## Release boundary

Debug APKs are generated artifacts and are not committed. A distributable release additionally requires a human-controlled keystore, legal review of privacy/terms, real-device validation, and sandbox/production validation with the relevant Supabase and Mercado Pago accounts. The application never installs updates silently.
