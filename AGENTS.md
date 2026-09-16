# Barber Flow contributor guide

These instructions apply to the entire repository.

## Product boundaries

- Barber Flow is a deterministic, offline-first Android scheduling application for barbershops.
- Keep conversation-domain code independent of Android and WhatsApp classes. Messaging integrations must implement the replaceable `MessagingAdapter` contract.
- Never commit credentials, signing material, personal customer data, full message bodies in diagnostics, or generated APKs.
- Do not claim physical-device, WhatsApp Business, Supabase, Mercado Pago, or release-signing validation without real evidence.

## Engineering practices

- Use Kotlin, Gradle Kotlin DSL, Jetpack Compose/Material 3, coroutines/Flow, and Room in the Android application.
- Store money as integer minor units and instants unambiguously; make the business time zone explicit.
- Prefer small, deterministic domain units and explicit state transitions. Make externally triggered operations idempotent.
- Preserve the offline path: scheduling and conversations must not require the backend.
- Apply least privilege, redact sensitive diagnostic values, and keep privileged backend secrets out of the APK.
- Add or update tests with behavior changes. Do not disable lint or tests to make CI pass.
- Record consequential architecture choices under `docs/decisions/`.

## Verification

Run `./scripts/check.sh` before committing. Individual entry points are documented in `README.md`. Mark checks that require credentials, Docker, Supabase CLI, ADB, or a physical device as pending rather than fabricating success.
