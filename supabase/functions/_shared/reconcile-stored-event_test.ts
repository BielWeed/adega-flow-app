import { createClient } from "@supabase/supabase-js";
import { reconcileStoredEvent } from "./reconcile-stored-event.ts";
const assert = (value: unknown) => {
  if (!value) throw new Error("assertion failed");
};
const checkout = "aaaaaaaa-aaaa-4aaa-8aaa-aaaaaaaaaaaa";
const eventId = "eeeeeeee-eeee-4eee-8eee-eeeeeeeeeeee";
const now = new Date(Date.now() - 1000).toISOString();
async function scenario(
  options: {
    missing?: boolean;
    mandate?: boolean;
    rpcError?: boolean;
    updateError?: boolean;
  },
  action: (
    calls: { url: string; method: string; body: Record<string, unknown> }[],
  ) => Promise<void>,
) {
  const calls: {
    url: string;
    method: string;
    body: Record<string, unknown>;
  }[] = [];
  const original = globalThis.fetch;
  const fake: typeof fetch = (input, init) => {
    const url = String(input);
    const method = init?.method ?? "GET";
    const body = init?.body ? JSON.parse(String(init.body)) : {};
    calls.push({ url, method, body });
    let result: unknown;
    if (url.startsWith("https://api.mercadopago.com/")) {
      assert(method === "GET");
      assert(init?.redirect === "error");
      if (url.endsWith("/preapproval/pre1")) {
        result = {
          id: "pre1",
          external_reference: checkout,
          collector_id: 77,
          status: "authorized",
          last_modified: now,
          auto_recurring: {
            transaction_amount: 19.9,
            currency_id: "BRL",
            frequency: 1,
            frequency_type: "months",
          },
        };
      } else if (url.endsWith("/v1/payments/101")) {
        result = {
          id: 101,
          external_reference: checkout,
          collector_id: 77,
          status: "approved",
          date_last_updated: now,
          date_approved: now,
          transaction_amount: 19.9,
          transaction_amount_refunded: 0,
          currency_id: "BRL",
          order: { id: 501 },
        };
      } else if (url.endsWith("/merchant_orders/501")) {
        result = {
          id: 501,
          external_reference: checkout,
          collector: { id: 77 },
          preference_id: "pref1",
          payments: [{ id: 101 }],
          last_updated: now,
        };
      } else throw new Error("unexpected provider request");
    } else if (url.includes("/rest/v1/checkout_intents")) {
      result = options.missing ? null : {
        id: checkout,
        plan: options.mandate ? "monthly" : "lifetime",
        amount_cents: 1990,
        currency: "BRL",
        provider_resource_id: options.mandate ? "pre1" : "pref1",
        state: "ready",
      };
    } else if (url.includes("/rest/v1/verified_payments")) result = null;
    else if (url.includes("/rest/v1/payment_events")) {
      assert(method === "PATCH");
      if (options.updateError) {
        return Promise.resolve(
          Response.json({ message: "db failure" }, { status: 500 }),
        );
      }
      result = null;
    } else if (url.includes("/rest/v1/rpc/")) {
      assert(method === "POST");
      if (options.rpcError) {
        return Promise.resolve(
          Response.json({ message: "db failure" }, { status: 500 }),
        );
      }
      result = null;
    } else throw new Error("unexpected database request");
    return Promise.resolve(Response.json(result));
  };
  globalThis.fetch = fake;
  try {
    const admin = createClient(
      "https://database.example.test",
      "fictional-service-key",
      {
        auth: { persistSession: false, autoRefreshToken: false },
        global: { fetch: fake },
      },
    );
    const event = {
      id: eventId,
      event_type: options.mandate ? "subscription_preapproval" : "payment",
      resource_id: options.mandate ? "pre1" : "101",
    };
    let result: string | undefined;
    let failed = false;
    try {
      result = await reconcileStoredEvent(
        admin,
        event,
        "fictional-provider-key",
        "77",
      );
    } catch {
      failed = true;
    }
    if (options.rpcError || options.updateError) assert(failed);
    else assert(result === (options.missing ? "deferred" : "applied"));
    await action(calls);
  } finally {
    globalThis.fetch = original;
  }
}
Deno.test("stored payment applies normalized RPC without separately marking processed", () =>
  scenario({}, (calls) => {
    const rpc = calls.find((c) => c.url.endsWith("/rpc/reconcile_payment"));
    assert(rpc?.body.p_event === eventId);
    assert(
      (rpc?.body.p_payment as Record<string, unknown>).checkout_id === checkout,
    );
    assert(!calls.some((c) => c.method === "PATCH"));
    return Promise.resolve();
  }));
Deno.test("stored mandate uses non granting RPC", () =>
  scenario({ mandate: true }, (calls) => {
    assert(calls.some((c) => c.url.endsWith("/rpc/record_verified_mandate")));
    assert(!calls.some((c) => c.url.endsWith("/rpc/reconcile_payment")));
    return Promise.resolve();
  }));
Deno.test("deferred event keeps processed_at intact and stores only safe reason", () =>
  scenario({ missing: true }, (calls) => {
    const patch = calls.find((c) => c.method === "PATCH");
    assert(patch?.body.processing_error === "intent_not_found");
    assert(Object.keys(patch!.body).join(",") === "processing_error");
    assert(!calls.some((c) => c.url.includes("/rpc/")));
    return Promise.resolve();
  }));
Deno.test("database completion and deferred persistence failures propagate", async () => {
  await scenario({ rpcError: true }, (calls) => {
    assert(!calls.some((c) => c.method === "PATCH"));
    return Promise.resolve();
  });
  await scenario({ missing: true, updateError: true }, () => Promise.resolve());
});
