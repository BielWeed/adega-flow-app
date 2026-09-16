import { createClient } from "@supabase/supabase-js";
import { json, requiredEnv } from "../_shared/http.ts";

import { hex, validSignature } from "../_shared/security.ts";
import { boundedJson } from "../_shared/provider-get.ts";
import { reconcileStoredEvent } from "../_shared/reconcile-stored-event.ts";
const encoder = new TextEncoder();

Deno.serve(async (request) => {
  if (request.method !== "POST") {
    return json({ error: "method_not_allowed" }, 405);
  }
  try {
    const payload = await boundedJson(request, 65_536) as Record<
      string,
      unknown
    >;
    const data = payload.data as { id?: string | number } | undefined;
    const resourceId = String(data?.id ?? "");
    if (
      !resourceId ||
      !(await validSignature(
        request,
        resourceId,
        requiredEnv("MERCADO_PAGO_WEBHOOK_SECRET"),
      ))
    ) return json({ error: "invalid_signature" }, 401);
    const raw = JSON.stringify(payload);
    const digest = hex(
      await crypto.subtle.digest("SHA-256", encoder.encode(raw)),
    );
    const admin = createClient(
      requiredEnv("SUPABASE_URL"),
      requiredEnv("SUPABASE_SERVICE_ROLE_KEY"),
      { auth: { persistSession: false } },
    );
    const type = String(payload.type ?? "");
    if (
      ![
        "payment",
        "subscription_preapproval",
        "subscription_authorized_payment",
      ].includes(type)
    ) {
      return json({ error: "unsupported_type" }, 400);
    }
    // The notification envelope ID/type is not covered by the provider MAC.
    const eventId = `${type}:${resourceId}:${
      request.headers.get("x-request-id")
    }`;
    const { data: inserted, error: insertError } = await admin.from(
      "payment_events",
    ).upsert({
      provider_event_id: eventId,
      event_type: String(payload.type ?? "unknown"),
      resource_id: resourceId,
      provider_created_at: payload.date_created ?? null,
      payload,
      payload_sha256: digest,
    }, { onConflict: "provider,provider_event_id", ignoreDuplicates: true })
      .select("id").maybeSingle();
    if (insertError) throw insertError;
    let eventRow = inserted;
    if (!eventRow) {
      const { data: existing, error } = await admin.from("payment_events")
        .select("id,processed_at")
        .eq("provider", "mercado_pago").eq("provider_event_id", eventId)
        .single();
      if (error) throw error;
      if (existing.processed_at) {
        return json({ accepted: true, duplicate: true });
      }
      eventRow = existing;
    }

    const result = await reconcileStoredEvent(
      admin,
      {
        id: eventRow.id,
        event_type: type,
        resource_id: resourceId,
      },
      requiredEnv("MERCADO_PAGO_ACCESS_TOKEN"),
      requiredEnv("MERCADO_PAGO_COLLECTOR_ID"),
    );
    if (result === "deferred") {
      return json({ error: "reconciliation_pending" }, 503);
    }
    return json({ accepted: true });
  } catch {
    console.error("mercado-pago webhook failure");
    return json({ error: "processing_failed" }, 500);
  }
});
