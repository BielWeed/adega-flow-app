import { createClient } from "@supabase/supabase-js";
import { reconcileStoredEvent } from "../functions/_shared/reconcile-stored-event.ts";

/** Inspect by default. Applying reads provider resources and calls reconciliation
 * RPCs; it never creates/retries a checkout or payment. No secrets in output. */
export async function main(args: string[]): Promise<number> {
  if (args.length === 1 && args[0] === "--help") {
    console.log(
      "reconcile-pending.ts --event-id UUID [--apply] (default: inspect only)",
    );
    return 0;
  }
  try {
    let eventId: string | undefined;
    let apply = false;
    for (let i = 0; i < args.length; i++) {
      if (args[i] === "--event-id" && eventId === undefined) {
        eventId = args[++i];
      } else if (args[i] === "--apply" && !apply) apply = true;
      else throw new Error("invalid_arguments");
    }
    if (
      !eventId ||
      !/^[0-9a-f]{8}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{12}$/i.test(
        eventId,
      )
    ) throw new Error("invalid_arguments");
    const required = (name: string) => {
      const value = Deno.env.get(name);
      if (!value) throw new Error("configuration_missing");
      return value;
    };
    const url = required("SUPABASE_URL");
    const parsed = new URL(url);
    if (
      parsed.username || parsed.password || parsed.search || parsed.hash ||
      (parsed.protocol !== "https:" &&
        !(parsed.protocol === "http:" &&
          ["localhost", "127.0.0.1", "[::1]"].includes(parsed.hostname)))
    ) throw new Error("invalid_origin");
    const admin = createClient(url, required("SUPABASE_SERVICE_ROLE_KEY"), {
      auth: { persistSession: false, autoRefreshToken: false },
    });
    const { data: event, error } = await admin.from("payment_events").select(
      "id,event_type,resource_id,processed_at,processing_error",
    )
      .eq("provider", "mercado_pago").eq("id", eventId).maybeSingle();
    if (error) throw error;
    if (!event) {
      console.log(JSON.stringify({ status: "event_not_found" }));
      return 1;
    }
    if (!apply) {
      console.log(JSON.stringify({
        mode: "inspect",
        status: event.processed_at ? "processed" : "pending",
        hasProcessingError: event.processing_error !== null,
        action: event.processed_at
          ? "none"
          : "explicit --apply required to reconsult and reconcile",
      }));
      return 0;
    }
    if (event.processed_at) {
      console.log(
        JSON.stringify({ mode: "apply", status: "already_processed" }),
      );
      return 0;
    }
    const status = await reconcileStoredEvent(
      admin,
      event,
      required("MERCADO_PAGO_ACCESS_TOKEN"),
      required("MERCADO_PAGO_COLLECTOR_ID"),
    );
    console.log(JSON.stringify({ mode: "apply", status }));
    return status === "applied" ? 0 : 2;
  } catch {
    console.error(
      "Reconciliation command failed; verify arguments, configuration and service availability.",
    );
    return 1;
  }
}
if (import.meta.main) Deno.exit(await main(Deno.args));
