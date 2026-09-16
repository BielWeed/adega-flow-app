import { licenseExpiry, validSignature } from "./security.ts";
const assert = (value: boolean) => {
  if (!value) throw new Error("assertion failed");
};
const now = 1_800_000_000_000;
Deno.test("active lifetime entitlement remains offline without expiry; revoked or unpaid lifetime cannot be signed", () => {
  const lifetime = {
    plan: "lifetime",
    status: "active",
    valid_until: null,
    offline_grace_until: null,
    revoked_at: null,
  };
  assert(licenseExpiry(lifetime, now) === null);
  assert(licenseExpiry(lifetime, now + 3650 * 86400_000) === null);
  for (
    const patch of [
      { status: "revoked" },
      { status: "blocked" },
      { status: "expired" },
      { status: "past_due" },
      { status: "trialing" },
      { revoked_at: new Date(now).toISOString() },
    ]
  ) {
    let failed = false;
    try {
      licenseExpiry({ ...lifetime, ...patch }, now);
    } catch {
      failed = true;
    }
    assert(failed);
  }
});
async function signed(ts: string, id = "ABC") {
  const key = await crypto.subtle.importKey(
    "raw",
    new TextEncoder().encode("test-secret"),
    { name: "HMAC", hash: "SHA-256" },
    false,
    ["sign"],
  );
  const bytes = await crypto.subtle.sign(
    "HMAC",
    key,
    new TextEncoder().encode(
      `id:${id.toLowerCase()};request-id:test;ts:${ts};`,
    ),
  );
  const signature = [...new Uint8Array(bytes)].map((b) =>
    b.toString(16).padStart(2, "0")
  ).join("");
  return new Request(`https://local.test?data.id=${id}`, {
    headers: {
      "x-request-id": "test",
      "x-signature": `ts=${ts},v1=${signature}`,
    },
  });
}
Deno.test("signature accepts seconds and milliseconds; rejects replay and body substitution", async () => {
  for (const ts of [String(now), String(now / 1000)]) {
    assert(await validSignature(await signed(ts), "ABC", "test-secret", now));
  }
  assert(
    !await validSignature(
      await signed(String(now - 600_000)),
      "ABC",
      "test-secret",
      now,
    ),
  );
  assert(
    !await validSignature(
      await signed(String(now)),
      "OTHER",
      "test-secret",
      now,
    ),
  );
  assert(!await validSignature(await signed(String(now)), "ABC", "wrong", now));
});
Deno.test("license cannot extend trial with grace or sign expired/revoked grants", () => {
  const base = {
    plan: "trial",
    status: "trialing",
    valid_until: new Date(now + 1000).toISOString(),
    offline_grace_until: new Date(now + 100000).toISOString(),
    revoked_at: null,
  };
  assert(licenseExpiry(base, now) === base.valid_until);
  for (
    const patch of [
      { status: "revoked" },
      { revoked_at: new Date(now).toISOString() },
      { valid_until: new Date(now - 1).toISOString() },
      { valid_until: null },
    ]
  ) {
    let failed = false;
    try {
      licenseExpiry({ ...base, ...patch }, now);
    } catch {
      failed = true;
    }
    assert(failed);
  }
});
