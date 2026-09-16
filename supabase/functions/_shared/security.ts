const encoder = new TextEncoder();
export const hex = (bytes: ArrayBuffer) =>
  [...new Uint8Array(bytes)].map((b) => b.toString(16).padStart(2, "0")).join(
    "",
  );
export async function validSignature(
  request: Request,
  resourceId: string,
  secret: string,
  now = Date.now(),
): Promise<boolean> {
  const queryId = new URL(request.url).searchParams.get("data.id");
  if (!queryId || queryId.toLowerCase() !== resourceId.toLowerCase()) {
    return false;
  }
  const requestId = request.headers.get("x-request-id");
  const fields = (request.headers.get("x-signature") ?? "").split(",").map(
    (p) => p.trim().split("="),
  );
  if (
    fields.length !== 2 || fields.some((p) => p.length !== 2) ||
    new Set(fields.map((p) => p[0])).size !== 2
  ) return false;
  const parts: Record<string, string> = Object.fromEntries(fields);
  if (
    !requestId || !/^\d{10}$|^\d{13}$/.test(parts.ts ?? "") ||
    !/^[a-f0-9]{64}$/i.test(parts.v1 ?? "")
  ) return false;
  const timestamp = Number(parts.ts) * (parts.ts.length === 10 ? 1000 : 1);
  if (Math.abs(now - timestamp) > 300_000) return false;
  const key = await crypto.subtle.importKey(
    "raw",
    encoder.encode(secret),
    { name: "HMAC", hash: "SHA-256" },
    false,
    ["verify"],
  );
  const signature = Uint8Array.from(
    parts.v1.match(/../g)!,
    (pair) => parseInt(pair, 16),
  );
  return crypto.subtle.verify(
    "HMAC",
    key,
    signature,
    encoder.encode(
      `id:${queryId.toLowerCase()};request-id:${requestId};ts:${parts.ts};`,
    ),
  );
}
export function licenseExpiry(
  license: {
    plan: string;
    status: string;
    valid_until: string | null;
    offline_grace_until: string | null;
    revoked_at: string | null;
  },
  now = Date.now(),
): string | null {
  if (
    license.revoked_at ||
    !["active", "trialing", "past_due"].includes(license.status)
  ) throw new Error("invalid_license");
  if (license.plan === "lifetime") {
    if (license.status !== "active") {
      throw new Error("invalid_lifetime_license");
    }
    return null;
  }
  const expiry = Date.parse(
    (license.plan === "trial"
      ? license.valid_until
      : license.offline_grace_until ?? license.valid_until) ?? "",
  );
  if (!Number.isFinite(expiry) || expiry <= now) {
    throw new Error("expired_license");
  }
  return new Date(expiry).toISOString();
}
