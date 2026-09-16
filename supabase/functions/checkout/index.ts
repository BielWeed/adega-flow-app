import { createClient } from "@supabase/supabase-js";
import { checkout, parseInput, type Store } from "../_shared/checkout.ts";
import { corsHeaders, json, requiredEnv } from "../_shared/http.ts";

Deno.serve(async (request) => {
  if (request.method === "OPTIONS") {
    return new Response("ok", { headers: corsHeaders });
  }
  if (request.method !== "POST") {
    return json({ error: "method_not_allowed" }, 405);
  }
  try {
    const auth = request.headers.get("authorization");
    if (!auth?.startsWith("Bearer ")) {
      return json({ error: "unauthorized" }, 401);
    }
    const client = createClient(
      requiredEnv("SUPABASE_URL"),
      requiredEnv("SUPABASE_ANON_KEY"),
      {
        global: { headers: { Authorization: auth } },
        auth: { persistSession: false },
      },
    );
    const { data, error } = await client.auth.getUser();
    if (error || !data.user?.email || !data.user.email_confirmed_at) {
      return json({ error: "unauthorized" }, 401);
    }
    // Bound request read, regardless of Content-Length supplied by the caller.
    const reader = request.body?.getReader();
    if (!reader) return json({ error: "invalid_request" }, 400);
    const chunks: Uint8Array[] = [];
    let size = 0;
    while (true) {
      const next = await reader.read();
      if (next.done) break;
      size += next.value.length;
      if (size > 4096) {
        await reader.cancel();
        return json({ error: "request_too_large" }, 413);
      }
      chunks.push(next.value);
    }
    const bytes = new Uint8Array(size);
    let offset = 0;
    for (const chunk of chunks) {
      bytes.set(chunk, offset);
      offset += chunk.length;
    }
    let input;
    try {
      input = parseInput(JSON.parse(new TextDecoder().decode(bytes)));
    } catch {
      return json({ error: "invalid_request" }, 400);
    }
    const service = createClient(
      requiredEnv("SUPABASE_URL"),
      requiredEnv("SUPABASE_SERVICE_ROLE_KEY"),
      { auth: { persistSession: false } },
    );
    const store: Store = {
      begin: async (actor, body, amount) => {
        const result = await service.rpc("begin_checkout", {
          p_actor: actor,
          p_business: body.businessId,
          p_device: body.deviceId,
          p_key: body.key,
          p_plan: body.plan,
          p_amount: amount,
        });
        if (result.error) {
          throw new Error(
            [
                "not authorized",
                "invalid device",
                "request conflict",
                "checkout already open",
              ].includes(result.error.message)
              ? result.error.message
              : "database_error",
          );
        }
        return result.data;
      },
      complete: async (id, resource, url) => {
        const result = await service.rpc("complete_checkout", {
          p_id: id,
          p_resource: resource,
          p_url: url,
        });
        if (result.error) throw new Error("database_error");
      },
      uncertain: async (id) => {
        const result = await service.from("checkout_intents").update({
          state: "uncertain",
          updated_at: new Date().toISOString(),
        }).eq("id", id).eq("state", "creating");
        if (result.error) throw new Error("database_error");
      },
    };
    const result = await checkout(
      { id: data.user.id, email: data.user.email },
      input,
      {
        monthlyCents: Deno.env.get("MONTHLY_PRICE_CENTS"),
        lifetimeCents: Deno.env.get("LIFETIME_PRICE_CENTS"),
        returnUrl: requiredEnv("CHECKOUT_RETURN_URL"),
        token: requiredEnv("MERCADO_PAGO_ACCESS_TOKEN"),
      },
      store,
    );
    return json({
      intentId: result.id ?? null,
      state: result.state,
      checkoutUrl: result.checkout_url ?? null,
      trialUntil: result.trial_until ?? null,
      providerValidation: "pending",
    }, result.state === "ready" ? 200 : 409);
  } catch (error) {
    const message = error instanceof Error ? error.message : "internal_error";
    if (message === "not authorized" || message === "invalid device") {
      return json({ error: "forbidden" }, 403);
    }
    if (
      ["request conflict", "checkout already open", "checkout_uncertain"]
        .includes(message)
    ) return json({ error: message.replaceAll(" ", "_") }, 409);
    if (message === "plan_unavailable") return json({ error: message }, 503);
    console.error("checkout failure");
    return json({ error: "checkout_unavailable" }, 503);
  }
});
