import { createClient } from "@supabase/supabase-js";
import { json, requiredEnv } from "../_shared/http.ts";

import { hex, validSignature } from "../_shared/security.ts";
const encoder = new TextEncoder();

Deno.serve(async (request) => {
  if (request.method !== "POST") {
    return json({ error: "method_not_allowed" }, 405);
  }
  try {
    const payload = await request.json() as Record<string, unknown>;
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
    if (!["payment", "subscription_preapproval"].includes(type)) {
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

    // Never trust payment status or business ownership from the notification body.
    const endpoint = type.includes("subscription")
      ? `preapproval/${encodeURIComponent(resourceId)}`
      : `v1/payments/${encodeURIComponent(resourceId)}`;
    const response = await fetch(`https://api.mercadopago.com/${endpoint}`, {
      headers: {
        Authorization: `Bearer ${requiredEnv("MERCADO_PAGO_ACCESS_TOKEN")}`,
      },
    });
    if (!response.ok) {
      throw new Error(`provider lookup failed: ${response.status}`);
    }
    const resource = await response.json() as Record<string, unknown>;
    if (String(resource.id).toLowerCase() !== resourceId.toLowerCase()) {
      throw new Error("resource_mismatch");
    }
    const providerUpdated = resource.last_modified ??
      resource.date_last_updated;
    if (
      typeof providerUpdated !== "string" ||
      !Number.isFinite(Date.parse(providerUpdated))
    ) throw new Error("invalid_provider_timestamp");
    const normalized = ({
      authorized: "active",
      approved: "active",
      pending: "past_due",
      paused: "past_due",
      cancelled: "expired",
      canceled: "expired",
      rejected: "blocked",
      refunded: "revoked",
      charged_back: "revoked",
    } as Record<string, string>)[String(resource.status)];
    if (!normalized) throw new Error("unsupported_provider_status");
    // A privileged checkout must bind this exact resource to a subscription first.
    // Never derive lifetime entitlement or ownership from unsigned notification fields.
    const { error: completionError } = await admin.rpc("apply_payment_event", {
      p_event: eventRow.id,
      p_resource: resourceId,
      p_type: type,
      p_status: normalized,
      p_updated: providerUpdated,
      p_period_end: resource.next_payment_date ?? null,
    });
    if (completionError) throw completionError;
    return json({ accepted: true });
  } catch {
    console.error("mercado-pago webhook failure");
    return json({ error: "processing_failed" }, 500);
  }
});
