import {
  type CheckoutIntent,
  reconcilePaymentEvent,
  type ReconciliationDependencies,
  ReconciliationError,
} from "./payment-reconciliation.ts";
const assert = (value: unknown) => {
  if (!value) throw new Error("assertion failed");
};
const reference = "aaaaaaaa-aaaa-4aaa-8aaa-aaaaaaaaaaaa";
const now = Date.parse("2026-02-01T12:00:00Z");
function fixtures(plan: "monthly" | "lifetime" = "monthly") {
  const intent: CheckoutIntent = {
    id: reference,
    plan,
    amount_cents: 1990,
    currency: "BRL",
    provider_resource_id: plan === "monthly" ? "pre1" : "pref1",
    state: "ready",
  };
  const payment = {
    id: 101,
    status: "approved",
    date_last_updated: "2026-02-01T11:00:00Z",
    date_approved: "2026-01-31T12:00:00Z",
    collector_id: 77,
    currency_id: "BRL",
    transaction_amount: "19.90",
    transaction_amount_refunded: 0,
    external_reference: reference,
    order: { id: 501, type: "mercadopago" },
  };
  const invoice = {
    id: 201,
    preapproval_id: "pre1",
    external_reference: reference,
    currency_id: "BRL",
    transaction_amount: "19.90",
    debit_date: "2026-01-31T12:00:00Z",
    last_modified: "2026-02-01T11:00:00Z",
    payment: { id: 101, status: "approved" },
  };
  const mandate = {
    id: "pre1",
    external_reference: reference,
    collector_id: 77,
    status: "authorized",
    last_modified: "2026-02-01T11:00:00Z",
    auto_recurring: {
      transaction_amount: 19.9,
      currency_id: "BRL",
      frequency: 1,
      frequency_type: "months",
    },
  };
  const order = {
    id: 501,
    external_reference: reference,
    preference_id: "pref1",
    collector: { id: 77 },
    payments: [{ id: 101 }],
    last_updated: "2026-02-01T11:00:00Z",
  };
  const resources: Record<string, unknown> = {
    "/v1/payments/101": payment,
    "/authorized_payments/201": invoice,
    "/preapproval/pre1": mandate,
    "/merchant_orders/501": order,
  };
  const calls: string[] = [];
  const deps: ReconciliationDependencies = {
    get: (path) => {
      calls.push(path);
      if (!(path in resources)) throw new Error("unexpected GET");
      return Promise.resolve(resources[path]);
    },
    findIntent: (id) => Promise.resolve(id === reference ? intent : null),
    findPayment: () => Promise.resolve(null),
    collectorId: "77",
    now: () => now,
  };
  return { intent, payment, invoice, mandate, order, resources, deps, calls };
}
async function rejects(action: () => Promise<unknown>) {
  let error: unknown;
  try {
    await action();
  } catch (caught) {
    error = caught;
  }
  assert(error instanceof ReconciliationError);
  assert((error as Error).message === "invalid_provider_resource");
}
Deno.test("monthly follows invoice mandate payment and caps UTC calendar month", async () => {
  const f = fixtures();
  const result = await reconcilePaymentEvent({
    type: "subscription_authorized_payment",
    resourceId: "201",
  }, f.deps);
  assert(result.kind === "payment");
  if (result.kind !== "payment") return;
  assert(result.payment.checkout_id === reference);
  assert(result.payment.invoice_id === "201");
  assert(result.payment.payment_id === "101");
  assert(result.payment.amount_cents === 1990);
  assert(result.payment.period_start === "2026-01-31T12:00:00.000Z");
  assert(result.payment.period_end === "2026-02-28T12:00:00.000Z");
  assert(result.payment.provider_resource_id === "pre1");
  assert(
    f.calls.includes("/v1/payments/101") &&
      f.calls.includes("/preapproval/pre1"),
  );
});
Deno.test("authorized mandate never becomes payment or entitlement", async () => {
  const f = fixtures();
  const result = await reconcilePaymentEvent({
    type: "subscription_preapproval",
    resourceId: "pre1",
  }, f.deps);
  assert(result.kind === "mandate");
  assert(!("payment" in result));
});
Deno.test("mandate canceled spelling is canonicalized for the SQL contract", async () => {
  const f = fixtures();
  f.mandate.status = "canceled";
  const result = await reconcilePaymentEvent({
    type: "subscription_preapproval",
    resourceId: "pre1",
  }, f.deps);
  assert(result.kind === "mandate" && result.status === "cancelled");
});
Deno.test("monthly payment without established invoice binding is deferred", async () => {
  const f = fixtures();
  const result = await reconcilePaymentEvent({
    type: "payment",
    resourceId: "101",
  }, f.deps);
  assert(
    result.kind === "deferred" && result.reason === "invoice_binding_missing",
  );
  assert(!f.calls.some((path) => path.includes("search")));
});
Deno.test("bound monthly refund reloads chain and removes contribution even if status approved", async () => {
  const f = fixtures();
  f.payment.transaction_amount_refunded = 0.01;
  f.deps.findPayment = () =>
    Promise.resolve({ intent: f.intent, invoiceId: "201" });
  const result = await reconcilePaymentEvent({
    type: "payment",
    resourceId: "101",
  }, f.deps);
  assert(result.kind === "payment");
  if (result.kind !== "payment") return;
  assert(result.payment.status === "refunded");
  assert(result.payment.refunded_cents === 1);
  assert(result.payment.invoice_id === "201");
});
Deno.test("lifetime requires matching merchant order preference and payment membership", async () => {
  const f = fixtures("lifetime");
  const result = await reconcilePaymentEvent({
    type: "payment",
    resourceId: "101",
  }, f.deps);
  assert(result.kind === "payment");
  if (result.kind !== "payment") return;
  assert(
    result.payment.period_start === null &&
      result.payment.period_end === null && result.payment.invoice_id === null,
  );
  assert(result.payment.provider_resource_id === "pref1");
  assert(f.calls.includes("/merchant_orders/501"));
});
Deno.test("refund of bound old payment survives invoice retry replacing current payment", async () => {
  const f = fixtures();
  f.payment.status = "refunded";
  f.payment.transaction_amount_refunded = 19.9;
  f.invoice.payment.id = 102;
  f.deps.findPayment = () =>
    Promise.resolve({ intent: f.intent, invoiceId: "201" });
  const result = await reconcilePaymentEvent({
    type: "payment",
    resourceId: "101",
  }, f.deps);
  assert(
    result.kind === "payment" && result.payment.payment_id === "101" &&
      result.payment.status === "refunded" &&
      result.payment.invoice_id === "201",
  );
  assert(!f.calls.includes("/v1/payments/102"));
});
Deno.test("cross account reference price currency and chain mismatches fail closed", async () => {
  const changes: ((f: ReturnType<typeof fixtures>) => void)[] = [
    (f) => {
      f.payment.collector_id = 88;
    },
    (f) => {
      f.payment.currency_id = "USD";
    },
    (f) => {
      f.payment.transaction_amount = "19.9001";
    },
    (f) => {
      f.invoice.external_reference = "other";
    },
    (f) => {
      f.mandate.collector_id = 88;
    },
    (f) => {
      f.invoice.preapproval_id = "other";
      f.resources["/preapproval/other"] = f.mandate;
    },
    (f) => {
      f.mandate.auto_recurring.frequency = 2;
    },
    (f) => {
      f.payment.id = 102;
    },
    (f) => {
      f.invoice.payment.id = 102;
      f.resources["/v1/payments/102"] = f.payment;
    },
  ];
  for (const change of changes) {
    const f = fixtures();
    change(f);
    await rejects(() =>
      reconcilePaymentEvent({
        type: "subscription_authorized_payment",
        resourceId: "201",
      }, f.deps)
    );
  }
  for (
    const change of [(f: ReturnType<typeof fixtures>) => {
      f.order.preference_id = "other";
    }, (f: ReturnType<typeof fixtures>) => {
      f.order.payments = [];
    }, (f: ReturnType<typeof fixtures>) => {
      f.order.collector.id = 88;
    }]
  ) {
    const f = fixtures("lifetime");
    change(f);
    await rejects(() =>
      reconcilePaymentEvent({ type: "payment", resourceId: "101" }, f.deps)
    );
  }
});
Deno.test("pending rejected cancelled refund chargeback statuses do not masquerade as approved", async () => {
  for (
    const [source, status] of [
      ["pending", "pending"],
      ["in_process", "pending"],
      ["authorized", "pending"],
      ["rejected", "rejected"],
      ["cancelled", "cancelled"],
      ["refunded", "refunded"],
      ["charged_back", "charged_back"],
    ]
  ) {
    const f = fixtures("lifetime");
    f.payment.status = source;
    const result = await reconcilePaymentEvent({
      type: "payment",
      resourceId: "101",
    }, f.deps);
    assert(result.kind === "payment" && result.payment.status === status);
  }
});
Deno.test("invalid future dates imprecise money and unsafe IDs are rejected", async () => {
  for (
    const date of [
      "not-date",
      "2026-02-31T12:00:00Z",
      "2026-02-01T12:06:00Z",
      "2026-02-01",
    ]
  ) {
    const f = fixtures();
    f.payment.date_last_updated = date;
    await rejects(() =>
      reconcilePaymentEvent({
        type: "subscription_authorized_payment",
        resourceId: "201",
      }, f.deps)
    );
  }
  for (const amount of ["19.90001", "1.99e1", "-19.90", "019.90", "NaN"]) {
    const f = fixtures();
    f.payment.transaction_amount = amount;
    await rejects(() =>
      reconcilePaymentEvent({
        type: "subscription_authorized_payment",
        resourceId: "201",
      }, f.deps)
    );
  }
  const f = fixtures();
  await rejects(() =>
    reconcilePaymentEvent({ type: "payment", resourceId: "../secrets" }, f.deps)
  );
  assert(f.calls.length === 0);
});
Deno.test("missing or uncertain checkout resource cannot grant and no payment on invoice defers", async () => {
  const f = fixtures();
  f.intent.provider_resource_id = null;
  f.intent.state = "uncertain";
  assert(
    (await reconcilePaymentEvent({
      type: "subscription_authorized_payment",
      resourceId: "201",
    }, f.deps)).kind === "deferred",
  );
  const g = fixtures();
  g.resources["/authorized_payments/201"] = { ...g.invoice, payment: null };
  const result = await reconcilePaymentEvent({
    type: "subscription_authorized_payment",
    resourceId: "201",
  }, g.deps);
  assert(
    result.kind === "deferred" && result.reason === "invoice_payment_missing",
  );
});
