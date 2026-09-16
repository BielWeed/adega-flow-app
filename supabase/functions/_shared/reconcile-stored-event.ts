import type { SupabaseClient } from "@supabase/supabase-js";
import {
  type CheckoutIntent,
  type PaymentTopic,
  reconcilePaymentEvent,
} from "./payment-reconciliation.ts";
import { providerGet } from "./provider-get.ts";
export interface StoredPaymentEvent {
  id: string;
  event_type: string;
  resource_id: string;
}
export async function reconcileStoredEvent(
  admin: SupabaseClient,
  event: StoredPaymentEvent,
  token: string,
  collectorId: string,
): Promise<"applied" | "deferred"> {
  if (
    !/^[0-9a-f]{8}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{12}$/i.test(
      event.id,
    ) ||
    !["payment", "subscription_preapproval", "subscription_authorized_payment"]
      .includes(event.event_type)
  ) throw new Error("invalid_stored_event");
  const findIntent = async (id: string): Promise<CheckoutIntent | null> => {
    const { data, error } = await admin.from("checkout_intents").select(
      "id,plan,amount_cents,currency,provider_resource_id,state",
    ).eq("id", id).maybeSingle();
    if (error) throw error;
    return data as CheckoutIntent | null;
  };
  const result = await reconcilePaymentEvent({
    type: event.event_type as PaymentTopic,
    resourceId: event.resource_id,
  }, {
    get: providerGet(token),
    collectorId,
    now: Date.now,
    findIntent,
    findPayment: async (id) => {
      const { data, error } = await admin.from("verified_payments").select(
        "checkout_id,invoice_id",
      ).eq("payment_id", id).maybeSingle();
      if (error) throw error;
      if (!data) return null;
      const intent = await findIntent(data.checkout_id);
      if (!intent) throw new Error("missing_bound_checkout");
      return { intent, invoiceId: data.invoice_id };
    },
  });
  if (result.kind === "deferred") {
    // Never overwrite a concurrent successful reconciliation with an old error.
    const { error } = await admin.from("payment_events").update({
      processing_error: result.reason,
    }).eq("id", event.id).is("processed_at", null);
    if (error) throw error;
    return "deferred";
  }
  const { error } = result.kind === "payment"
    ? await admin.rpc("reconcile_payment", {
      p_event: event.id,
      p_payment: result.payment,
    })
    : await admin.rpc("record_verified_mandate", {
      p_event: event.id,
      p_mandate: result,
    });
  if (error) throw error;
  return "applied";
}
