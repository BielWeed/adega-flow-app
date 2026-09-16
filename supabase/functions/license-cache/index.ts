import { createClient } from "@supabase/supabase-js";
import { corsHeaders, json, requiredEnv } from "../_shared/http.ts";
import { licenseExpiry } from "../_shared/security.ts";

const encoder = new TextEncoder();
const base64url = (value: Uint8Array | string) => {
  const bytes = typeof value === "string" ? encoder.encode(value) : value;
  let binary = "";
  bytes.forEach((byte) => binary += String.fromCharCode(byte));
  return btoa(binary).replaceAll("+", "-").replaceAll("/", "_").replace(
    /=+$/,
    "",
  );
};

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
    const { data: userResult, error: userError } = await client.auth.getUser();
    if (userError || !userResult.user) {
      return json({ error: "unauthorized" }, 401);
    }
    const body = await request.json() as {
      businessId?: string;
      deviceId?: string;
    };
    if (!body.businessId || !body.deviceId) {
      return json({ error: "invalid_request" }, 400);
    }
    const { data: device, error: deviceError } = await client.from("devices")
      .select("id").eq("id", body.deviceId).eq("business_id", body.businessId)
      .is("revoked_at", null).maybeSingle();
    if (deviceError) throw deviceError;
    if (!device) return json({ error: "invalid_device" }, 403);
    const { data, error } = await client.from("licenses").select(
      "id,business_id,device_id,plan,status,valid_until,offline_grace_until,revoked_at",
    )
      .eq("business_id", body.businessId).eq("device_id", body.deviceId)
      .in("status", ["trialing", "active", "past_due"]).maybeSingle();
    if (error) throw error;
    if (!data) return json({ error: "license_not_found" }, 404);
    let expiresAt: string | null;
    try {
      expiresAt = licenseExpiry(data);
    } catch {
      return json({ error: "license_expired_or_revoked" }, 403);
    }
    const claims = {
      version: 1,
      licenseId: data.id,
      businessId: data.business_id,
      deviceId: data.device_id,
      plan: data.plan,
      status: data.status,
      issuedAt: new Date().toISOString(),
      expiresAt,
    };
    const header = {
      alg: "ES256",
      typ: "JWT",
      kid: requiredEnv("LICENSE_SIGNING_KEY_ID"),
    };
    const signingInput = `${base64url(JSON.stringify(header))}.${
      base64url(JSON.stringify(claims))
    }`;
    const key = await crypto.subtle.importKey(
      "jwk",
      JSON.parse(requiredEnv("LICENSE_SIGNING_PRIVATE_JWK")),
      { name: "ECDSA", namedCurve: "P-256" },
      false,
      ["sign"],
    );
    const signature = new Uint8Array(
      await crypto.subtle.sign(
        { name: "ECDSA", hash: "SHA-256" },
        key,
        encoder.encode(signingInput),
      ),
    );
    return json({ token: `${signingInput}.${base64url(signature)}`, claims });
  } catch {
    console.error("license-cache failure");
    return json({ error: "internal_error" }, 500);
  }
});
