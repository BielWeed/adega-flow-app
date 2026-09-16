export type Plan = "monthly" | "lifetime";
export interface CheckoutInput {
  businessId: string;
  deviceId: string;
  key: string;
  plan: Plan;
}
export interface Intent {
  id: string;
  state: string;
  amount_cents: number;
  plan: Plan;
  checkout_url: string | null;
  should_create: boolean;
  trial_until?: string;
}
export interface Store {
  begin(actor: string, input: CheckoutInput, amount: number): Promise<Intent>;
  complete(id: string, resource: string, url: string): Promise<void>;
  uncertain(id: string): Promise<void>;
}
export interface Config {
  monthlyCents?: string;
  lifetimeCents?: string;
  returnUrl: string;
  token: string;
}
export interface Actor {
  id: string;
  email: string;
}
export function parseInput(value: unknown): CheckoutInput {
  if (!value || typeof value !== "object" || Array.isArray(value)) {
    throw new Error("invalid_request");
  }
  const body = value as Record<string, unknown>;
  if (Object.keys(body).sort().join(",") !== "businessId,deviceId,key,plan") {
    throw new Error("invalid_request");
  }
  const uuid =
    /^[0-9a-f]{8}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{12}$/i;
  for (const key of ["businessId", "deviceId", "key"]) {
    if (typeof body[key] !== "string" || !uuid.test(body[key])) {
      throw new Error("invalid_request");
    }
  }
  if (body.plan !== "monthly" && body.plan !== "lifetime") {
    throw new Error("invalid_request");
  }
  return body as unknown as CheckoutInput;
}
function cents(value: string | undefined): number {
  if (!value || !/^[1-9][0-9]{0,7}$/.test(value)) {
    throw new Error("plan_unavailable");
  }
  return Number(value);
}
function safeUrl(value: unknown, provider = false): string {
  if (typeof value !== "string" || value.length > 2048) {
    throw new Error("invalid_url");
  }
  const url = new URL(value);
  if (
    url.protocol !== "https:" || url.username || url.password || url.port ||
    url.hash
  ) throw new Error("invalid_url");
  if (
    provider &&
    !["www.mercadopago.com.br", "mercadopago.com.br"].includes(url.hostname)
  ) throw new Error("invalid_url");
  return value;
}
export async function checkout(
  actor: Actor,
  input: CheckoutInput,
  config: Config,
  store: Store,
  fetcher: typeof fetch = fetch,
): Promise<Intent> {
  parseInput(input);
  if (
    !actor.id || !actor.email || actor.email.length > 254 ||
    !actor.email.includes("@")
  ) throw new Error("invalid_user");
  const amount = cents(
    input.plan === "monthly"
      ? config.monthlyCents ?? "1990"
      : config.lifetimeCents,
  );
  const back = safeUrl(config.returnUrl);
  if (!config.token) throw new Error("configuration_missing");
  const intent = await store.begin(actor.id, input, amount);
  if (!intent.should_create) return intent;
  try {
    if (
      intent.plan !== input.plan || intent.amount_cents !== amount ||
      intent.state !== "creating"
    ) throw new Error("intent_mismatch");
    const common = { external_reference: intent.id };
    const recurring = {
      frequency: 1,
      frequency_type: "months",
      transaction_amount: amount / 100,
      currency_id: "BRL",
    };
    const items = [{
      id: "barber-flow-lifetime",
      title: "Barber Flow vitalício",
      quantity: 1,
      currency_id: "BRL",
      unit_price: amount / 100,
    }];
    const body = input.plan === "monthly"
      ? {
        ...common,
        reason: "Barber Flow mensal",
        payer_email: actor.email,
        auto_recurring: recurring,
        back_url: back,
        status: "pending",
      }
      : {
        ...common,
        items,
        payer: { email: actor.email },
        back_urls: { success: back, pending: back, failure: back },
      };
    const response = await fetcher(
      `https://api.mercadopago.com${
        input.plan === "monthly" ? "/preapproval" : "/checkout/preferences"
      }`,
      {
        method: "POST",
        redirect: "error",
        signal: AbortSignal.timeout(15000),
        headers: {
          Authorization: `Bearer ${config.token}`,
          "Content-Type": "application/json",
        },
        body: JSON.stringify(body),
      },
    );
    if (!response.ok) throw new Error("provider_failure");
    const data = await response.json();
    if (
      !data || typeof data.id !== "string" ||
      !/^[a-zA-Z0-9_-]{1,200}$/.test(data.id)
    ) throw new Error("provider_invalid");
    const url = safeUrl(data.init_point, true);
    if (
      data.external_reference !== undefined &&
      data.external_reference !== intent.id
    ) throw new Error("provider_mismatch");
    if (
      data.auto_recurring !== undefined &&
      (data.auto_recurring?.currency_id !== "BRL" ||
        Number(data.auto_recurring?.transaction_amount) !== amount / 100 ||
        data.auto_recurring?.frequency !== 1 ||
        data.auto_recurring?.frequency_type !== "months")
    ) throw new Error("provider_mismatch");
    if (
      data.items !== undefined &&
      (!Array.isArray(data.items) || data.items.length !== 1 ||
        data.items[0]?.currency_id !== "BRL" || data.items[0]?.quantity !== 1 ||
        Number(data.items[0]?.unit_price) !== amount / 100)
    ) throw new Error("provider_mismatch");
    await store.complete(intent.id, data.id, url);
    return {
      ...intent,
      state: "ready",
      checkout_url: url,
      should_create: false,
    };
  } catch {
    // Failure to persist this marker still leaves the original creating claim;
    // neither state is eligible for another provider POST.
    await store.uncertain(intent.id);
    throw new Error("checkout_uncertain");
  }
}
