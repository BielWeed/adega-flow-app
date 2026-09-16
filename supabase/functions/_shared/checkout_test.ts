import { checkout, type Intent, parseInput, type Store } from "./checkout.ts";
const assert = (value: unknown) => {
  if (!value) throw new Error("assertion failed");
};
const input = {
  businessId: "aaaaaaaa-aaaa-4aaa-8aaa-aaaaaaaaaaaa",
  deviceId: "dddddddd-dddd-4ddd-8ddd-dddddddddddd",
  key: "eeeeeeee-eeee-4eee-8eee-eeeeeeeeeeee",
  plan: "monthly" as const,
};
const actor = {
  id: "11111111-1111-4111-8111-111111111111",
  email: "owner@example.test",
};
const config = {
  returnUrl: "https://barber.example.test/return",
  token: "test-only",
};
function store(patch: Partial<Intent> = {}) {
  const state = {
    id: input.key,
    state: "creating",
    amount_cents: 1990,
    plan: input.plan,
    checkout_url: null,
    should_create: true,
    ...patch,
  } as Intent;
  let completed = 0, uncertain = 0;
  const value: Store = {
    begin: () => Promise.resolve(state),
    complete: () => {
      completed++;
      return Promise.resolve();
    },
    uncertain: () => {
      uncertain++;
      return Promise.resolve();
    },
  };
  return { value, state, counts: () => ({ completed, uncertain }) };
}
async function fails(action: () => unknown | Promise<unknown>) {
  let failed = false;
  try {
    await action();
  } catch {
    failed = true;
  }
  assert(failed);
}
Deno.test("checkout accepts exact input and rejects client pricing or redirect fields", () => {
  assert(parseInput(input).plan === "monthly");
  for (
    const bad of [
      { ...input, amount: 1 },
      { ...input, payer_email: "other@example.test" },
      { ...input, returnUrl: "https://evil.test" },
      { ...input, plan: "trial" },
      { ...input, key: "invalid" },
      null,
    ]
  ) {
    let thrown = false;
    try {
      parseInput(bad);
    } catch {
      thrown = true;
    }
    assert(thrown);
  }
});
Deno.test("monthly sends authenticated email and server price without trial or card; validates echo", async () => {
  const s = store();
  let calls = 0;
  const fake: typeof fetch = (url, init) => {
    calls++;
    assert(url === "https://api.mercadopago.com/preapproval");
    assert(init?.redirect === "error");
    assert(init?.signal);
    const body = JSON.parse(String(init?.body));
    assert(body.payer_email === actor.email);
    assert(body.auto_recurring.transaction_amount === 19.9);
    assert(body.auto_recurring.currency_id === "BRL");
    assert(body.status === "pending");
    assert(!body.card_token_id);
    assert(!body.auto_recurring.free_trial);
    assert(body.external_reference === input.key);
    return Promise.resolve(Response.json({
      id: "provider1",
      init_point:
        "https://www.mercadopago.com.br/subscriptions/checkout?preapproval_id=provider1",
      external_reference: input.key,
      auto_recurring: body.auto_recurring,
    }));
  };
  const result = await checkout(actor, input, config, s.value, fake);
  assert(result.state === "ready");
  assert(calls === 1);
  assert(s.counts().completed === 1);
});
Deno.test("existing and uncertain intents and active trial never create again", async () => {
  for (const state of ["ready", "creating", "uncertain", "trial_active"]) {
    const s = store({ state, should_create: false });
    await checkout(actor, input, config, s.value, () => {
      throw new Error("must not call provider");
    });
    assert(s.counts().uncertain === 0);
  }
});
Deno.test("lifetime unavailable without configured price; configured preference separate", async () => {
  const lifetime = { ...input, plan: "lifetime" as const };
  await fails(() => checkout(actor, lifetime, config, store().value));
  const s = store({ plan: "lifetime", amount_cents: 12990 });
  await checkout(
    actor,
    lifetime,
    { ...config, lifetimeCents: "12990" },
    s.value,
    (url, init) => {
      assert(String(url).endsWith("/checkout/preferences"));
      const b = JSON.parse(String(init?.body));
      assert(b.items[0].unit_price === 129.9);
      assert(b.items[0].quantity === 1);
      return Promise.resolve(Response.json({
        id: "pref1",
        init_point:
          "https://www.mercadopago.com.br/checkout/v1/redirect?pref_id=pref1",
        external_reference: input.key,
        items: b.items,
      }));
    },
  );
  assert(s.counts().completed === 1);
});
Deno.test("unsafe or malformed provider responses become uncertain without completing", async () => {
  const urls = [
    "http://www.mercadopago.com.br/x",
    "https://www.mercadopago.com.br.evil.test/x",
    "https://user@www.mercadopago.com.br/x",
    "https://www.mercadopago.com.br:444/x",
  ];
  for (
    const response of [
      ...urls.map((init_point) => Response.json({ id: "p", init_point })),
      new Response("not json"),
      Response.json({ error: "failure" }, { status: 500 }),
      Response.json({
        id: "p",
        init_point: "https://www.mercadopago.com.br/x",
        external_reference: "other",
      }),
      Response.json({
        id: "p",
        init_point: "https://www.mercadopago.com.br/x",
        auto_recurring: { currency_id: "USD", transaction_amount: 19.9 },
      }),
      Response.json({
        id: "p",
        init_point: "https://www.mercadopago.com.br/x",
        auto_recurring: {
          currency_id: "BRL",
          transaction_amount: 19.9001,
          frequency: 1,
          frequency_type: "months",
        },
      }),
    ]
  ) {
    const s = store();
    await fails(() =>
      checkout(actor, input, config, s.value, () => Promise.resolve(response))
    );
    assert(s.counts().uncertain === 1);
    assert(s.counts().completed === 0);
  }
});
Deno.test("network timeout and failed persistence never retry provider", async () => {
  const s = store();
  let calls = 0;
  await fails(() =>
    checkout(actor, input, config, s.value, () => {
      calls++;
      throw new Error("timeout");
    })
  );
  assert(calls === 1);
  assert(s.counts().uncertain === 1);
  const broken = store();
  broken.value.complete = () => Promise.reject(new Error("database"));
  await fails(() =>
    checkout(
      actor,
      input,
      config,
      broken.value,
      () =>
        Promise.resolve(Response.json({
          id: "p",
          init_point: "https://www.mercadopago.com.br/x",
        })),
    )
  );
  assert(broken.counts().uncertain === 1);
});
