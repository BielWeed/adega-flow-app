export interface CheckoutIntent {
  id: string;
  plan: "monthly" | "lifetime";
  amount_cents: number;
  currency: string;
  provider_resource_id: string | null;
  state: string;
}
export interface PaymentBinding {
  intent: CheckoutIntent;
  invoiceId: string | null;
}
export interface ReconciliationDependencies {
  /** Relative provider paths only. Caller supplies authenticated bounded GET. */
  get(path: string): Promise<unknown>;
  findIntent(externalReference: string): Promise<CheckoutIntent | null>;
  findPayment(paymentId: string): Promise<PaymentBinding | null>;
  collectorId: string;
  now(): number;
}
export type PaymentStatus =
  | "approved"
  | "pending"
  | "rejected"
  | "cancelled"
  | "refunded"
  | "charged_back";
export interface NormalizedPayment {
  checkout_id: string;
  payment_id: string;
  invoice_id: string | null;
  status: PaymentStatus;
  provider_updated_at: string;
  amount_cents: number;
  refunded_cents: number;
  currency: "BRL";
  period_start: string | null;
  period_end: string | null;
  provider_resource_id: string;
}
export type ReconciliationResult =
  | { kind: "payment"; payment: NormalizedPayment }
  | {
    kind: "mandate";
    checkout_id: string;
    provider_resource_id: string;
    status: string;
    provider_updated_at: string;
  }
  | {
    kind: "deferred";
    reason:
      | "intent_not_found"
      | "checkout_not_bound"
      | "invoice_binding_missing"
      | "invoice_payment_missing";
  };
export type PaymentTopic =
  | "payment"
  | "subscription_preapproval"
  | "subscription_authorized_payment";
export class ReconciliationError extends Error {
  constructor() {
    super("invalid_provider_resource");
    this.name = "ReconciliationError";
  }
}
type Resource = Record<string, unknown>;
function check(value: unknown): asserts value {
  if (!value) throw new ReconciliationError();
}
function object(value: unknown): Resource {
  check(value !== null && typeof value === "object" && !Array.isArray(value));
  return value as Resource;
}
function id(value: unknown): string {
  if (typeof value === "number") {
    check(Number.isSafeInteger(value) && value > 0);
  } else check(typeof value === "string");
  const result = String(value);
  check(/^[a-zA-Z0-9_-]{1,200}$/.test(result));
  return result;
}
function reference(value: unknown): string {
  check(
    typeof value === "string" &&
      /^[0-9a-f]{8}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{12}$/.test(
        value,
      ),
  );
  return value;
}
function cents(value: unknown): number {
  check(
    typeof value === "string" ||
      (typeof value === "number" && Number.isFinite(value)),
  );
  const text = String(value);
  check(/^(0|[1-9][0-9]{0,7})(\.[0-9]{1,2})?$/.test(text));
  const [whole, fraction = ""] = text.split(".");
  const amount = Number(whole) * 100 + Number(fraction.padEnd(2, "0"));
  check(Number.isSafeInteger(amount) && amount <= 99999999);
  return amount;
}
function timestamp(value: unknown, now: number): string {
  check(typeof value === "string");
  const match =
    /^(\d{4})-(\d{2})-(\d{2})T(\d{2}):(\d{2}):(\d{2})(?:\.\d{1,3})?(Z|[+-]\d{2}:\d{2})$/
      .exec(value);
  check(match);
  const [year, month, day, hour, minute, second] = match.slice(1, 7).map(
    Number,
  );
  check(
    year >= 2000 && month >= 1 && month <= 12 && day >= 1 &&
      day <= new Date(Date.UTC(year, month, 0)).getUTCDate() && hour <= 23 &&
      minute <= 59 && second <= 59,
  );
  const zone = match[7];
  if (zone !== "Z") {
    check(Number(zone.slice(1, 3)) <= 14 && Number(zone.slice(4)) <= 59);
  }
  const parsed = Date.parse(value);
  check(Number.isFinite(parsed) && parsed <= now + 300000);
  return new Date(parsed).toISOString();
}
function monthEnd(start: string): string {
  const value = new Date(start);
  const day = value.getUTCDate();
  value.setUTCDate(1);
  value.setUTCMonth(value.getUTCMonth() + 1);
  const last = new Date(
    Date.UTC(value.getUTCFullYear(), value.getUTCMonth() + 1, 0),
  ).getUTCDate();
  value.setUTCDate(Math.min(day, last));
  return value.toISOString();
}
function validateIntent(intent: CheckoutIntent): void {
  reference(intent.id);
  check(intent.plan === "monthly" || intent.plan === "lifetime");
  check(
    intent.currency === "BRL" && Number.isSafeInteger(intent.amount_cents) &&
      intent.amount_cents > 0 && intent.amount_cents <= 99999999,
  );
  check(["creating", "uncertain", "ready", "closed"].includes(intent.state));
}
function price(resource: Resource, intent: CheckoutIntent): void {
  check(
    resource.currency_id === intent.currency &&
      cents(resource.transaction_amount) === intent.amount_cents,
  );
}
function validateMandate(
  resource: Resource,
  intent: CheckoutIntent,
  collector: string,
  now: number,
): string {
  check(
    intent.plan === "monthly" &&
      id(resource.id) === intent.provider_resource_id,
  );
  check(
    reference(resource.external_reference) === intent.id &&
      id(resource.collector_id) === collector,
  );
  const recurring = object(resource.auto_recurring);
  price(recurring, intent);
  check(recurring.frequency === 1 && recurring.frequency_type === "months");
  check(
    ["pending", "authorized", "paused", "cancelled", "canceled"].includes(
      String(resource.status),
    ),
  );
  return timestamp(resource.last_modified, now);
}
function paymentStatus(value: unknown, refund: number): PaymentStatus {
  const statuses: Record<string, PaymentStatus> = {
    approved: "approved",
    pending: "pending",
    in_process: "pending",
    in_mediation: "pending",
    authorized: "pending",
    rejected: "rejected",
    cancelled: "cancelled",
    canceled: "cancelled",
    refunded: "refunded",
    charged_back: "charged_back",
  };
  check(typeof value === "string" && Object.hasOwn(statuses, value));
  if (value === "charged_back") return "charged_back";
  return refund > 0 ? "refunded" : statuses[value];
}
function normalize(
  payment: Resource,
  expectedId: string,
  intent: CheckoutIntent,
  invoiceId: string | null,
  periodStart: string | null,
  collector: string,
  now: number,
): NormalizedPayment {
  check(
    id(payment.id) === expectedId && id(payment.collector_id) === collector,
  );
  check(reference(payment.external_reference) === intent.id);
  price(payment, intent);
  const refund = cents(payment.transaction_amount_refunded);
  check(refund <= intent.amount_cents);
  const status = paymentStatus(payment.status, refund);
  const updated = timestamp(payment.date_last_updated, now);
  if (status === "approved") {
    check(
      Date.parse(timestamp(payment.date_approved, now)) <= Date.parse(updated),
    );
  } else if (
    payment.date_approved !== null && payment.date_approved !== undefined
  ) timestamp(payment.date_approved, now);
  check(intent.provider_resource_id !== null);
  return {
    checkout_id: intent.id,
    payment_id: expectedId,
    invoice_id: invoiceId,
    status,
    provider_updated_at: updated,
    amount_cents: intent.amount_cents,
    refunded_cents: refund,
    currency: "BRL",
    period_start: periodStart,
    period_end: periodStart === null ? null : monthEnd(periodStart),
    provider_resource_id: intent.provider_resource_id,
  };
}

export async function reconcilePaymentEvent(
  event: { type: PaymentTopic; resourceId: string },
  deps: ReconciliationDependencies,
): Promise<ReconciliationResult> {
  const resourceId = id(event.resourceId);
  check(
    typeof deps.collectorId === "string" &&
      /^[1-9][0-9]*$/.test(deps.collectorId),
  );
  const now = deps.now();
  check(Number.isSafeInteger(now) && now > 0);
  const get = async (path: string): Promise<Resource> =>
    object(await deps.get(path));
  const bound = (intent: CheckoutIntent): boolean => {
    validateIntent(intent);
    if (intent.provider_resource_id === null) return false;
    id(intent.provider_resource_id);
    return intent.state === "ready" || intent.state === "closed";
  };
  const deferred = (
    reason: Extract<ReconciliationResult, { kind: "deferred" }>["reason"],
  ): ReconciliationResult => ({ kind: "deferred", reason });
  const invoicePayment = async (
    invoice: Resource,
    invoiceId: string,
    intent: CheckoutIntent,
    payment?: Resource,
    expectedPayment?: string,
  ): Promise<ReconciliationResult> => {
    check(id(invoice.id) === invoiceId && intent.plan === "monthly");
    check(reference(invoice.external_reference) === intent.id);
    price(invoice, intent);
    timestamp(invoice.last_modified, now);
    const start = timestamp(invoice.debit_date, now);
    check(id(invoice.preapproval_id) === intent.provider_resource_id);
    const mandate = await get(`/preapproval/${id(invoice.preapproval_id)}`);
    validateMandate(mandate, intent, deps.collectorId, now);
    if (
      expectedPayment === undefined &&
      (invoice.payment === null || invoice.payment === undefined)
    ) {
      return deferred("invoice_payment_missing");
    }
    // A trusted ledger binding remains proof for a previous attempt even after
    // the invoice points at a newer payment. Never infer that binding from HTTP.
    const paymentId = expectedPayment ?? id(object(invoice.payment).id);
    const resource = payment ?? await get(`/v1/payments/${paymentId}`);
    return {
      kind: "payment",
      payment: normalize(
        resource,
        paymentId,
        intent,
        invoiceId,
        start,
        deps.collectorId,
        now,
      ),
    };
  };
  if (event.type === "subscription_preapproval") {
    const mandate = await get(`/preapproval/${resourceId}`);
    check(id(mandate.id) === resourceId);
    const intent = await deps.findIntent(reference(mandate.external_reference));
    if (intent === null) return deferred("intent_not_found");
    if (!bound(intent)) return deferred("checkout_not_bound");
    return {
      kind: "mandate",
      checkout_id: intent.id,
      provider_resource_id: resourceId,
      status: mandate.status === "canceled" ? "cancelled" : String(mandate.status),
      provider_updated_at: validateMandate(
        mandate,
        intent,
        deps.collectorId,
        now,
      ),
    };
  }
  if (event.type === "subscription_authorized_payment") {
    const invoice = await get(`/authorized_payments/${resourceId}`);
    check(id(invoice.id) === resourceId);
    const intent = await deps.findIntent(reference(invoice.external_reference));
    if (intent === null) return deferred("intent_not_found");
    if (!bound(intent)) return deferred("checkout_not_bound");
    return invoicePayment(invoice, resourceId, intent);
  }
  check(event.type === "payment");
  const payment = await get(`/v1/payments/${resourceId}`);
  check(id(payment.id) === resourceId);
  const previous = await deps.findPayment(resourceId);
  const intent = previous?.intent ??
    await deps.findIntent(reference(payment.external_reference));
  if (intent === null) return deferred("intent_not_found");
  if (!bound(intent)) return deferred("checkout_not_bound");
  // Validate the financial snapshot even when the missing invoice forces defer.
  normalize(payment, resourceId, intent, null, null, deps.collectorId, now);
  if (intent.plan === "monthly") {
    if (previous?.invoiceId === null || previous?.invoiceId === undefined) {
      return deferred("invoice_binding_missing");
    }
    const invoiceId = id(previous.invoiceId);
    return invoicePayment(
      await get(`/authorized_payments/${invoiceId}`),
      invoiceId,
      intent,
      payment,
      resourceId,
    );
  }
  check(previous === null || previous.invoiceId === null);
  const orderId = id(object(payment.order).id);
  const order = await get(`/merchant_orders/${orderId}`);
  check(
    id(order.id) === orderId &&
      id(order.preference_id) === intent.provider_resource_id,
  );
  check(
    reference(order.external_reference) === intent.id &&
      id(object(order.collector).id) === deps.collectorId,
  );
  timestamp(order.last_updated, now);
  check(
    Array.isArray(order.payments) &&
      order.payments.some((value) => id(object(value).id) === resourceId),
  );
  return {
    kind: "payment",
    payment: normalize(
      payment,
      resourceId,
      intent,
      null,
      null,
      deps.collectorId,
      now,
    ),
  };
}
