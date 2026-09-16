/** Fixed provider origin. Redirects must never receive the access token. */
export function providerGet(token: string, fetcher: typeof fetch = fetch) {
  return async (path: string): Promise<unknown> => {
    if (
      !/^\/(preapproval|authorized_payments|v1\/payments|merchant_orders)\/[a-zA-Z0-9_-]{1,200}$/
        .test(path)
    ) {
      throw new Error("invalid_provider_path");
    }
    const response = await fetcher(`https://api.mercadopago.com${path}`, {
      headers: { Authorization: `Bearer ${token}`, Accept: "application/json" },
      redirect: "error",
      signal: AbortSignal.timeout(15_000),
    });
    if (!response.ok) {
      await response.body?.cancel();
      throw new Error("provider_unavailable");
    }
    return boundedJson(response, 262_144);
  };
}

export async function boundedJson(
  message: Request | Response,
  maxBytes: number,
): Promise<unknown> {
  const reader = message.body?.getReader();
  if (!reader) throw new Error("missing_body");
  const chunks: Uint8Array[] = [];
  let size = 0;
  try {
    while (true) {
      const { done, value } = await reader.read();
      if (done) break;
      size += value.length;
      if (size > maxBytes) throw new Error("body_too_large");
      chunks.push(value);
    }
  } finally {
    await reader.cancel();
    reader.releaseLock();
  }
  const bytes = new Uint8Array(size);
  let offset = 0;
  for (const chunk of chunks) {
    bytes.set(chunk, offset);
    offset += chunk.length;
  }
  return JSON.parse(new TextDecoder("utf-8", { fatal: true }).decode(bytes));
}
