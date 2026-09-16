import { boundedJson, providerGet } from "./provider-get.ts";
function assert(value: unknown): asserts value {
  if (!value) throw new Error("assertion failed");
}
async function rejects(action: () => Promise<unknown>) {
  try {
    await action();
  } catch {
    return;
  }
  throw new Error("expected rejection");
}
Deno.test("provider GET fixes origin, refuses redirects and bounds payload", async () => {
  let calls = 0;
  const get = providerGet(
    "synthetic",
    ((url: string | URL | Request, init?: RequestInit) => {
      calls++;
      assert(String(url) === "https://api.mercadopago.com/v1/payments/123");
      assert(init?.redirect === "error" && init.signal != null);
      assert(
        new Headers(init.headers).get("authorization") === "Bearer synthetic",
      );
      return Promise.resolve(new Response('{"id":123}'));
    }) as typeof fetch,
  );
  assert((await get("/v1/payments/123") as { id: number }).id === 123);
  await rejects(() => get("https://evil.invalid/x"));
  await rejects(() => get("/v1/payments/../x"));
  assert(calls === 1);
  await rejects(() =>
    boundedJson(new Response('"' + "a".repeat(30) + '"'), 20)
  );
  await rejects(() =>
    providerGet(
      "synthetic",
      (() =>
        Promise.resolve(new Response("", { status: 302 }))) as typeof fetch,
    )("/v1/payments/123")
  );
});
