import { useEffect, useState } from "react";
import { useTranslation } from "react-i18next";
import { httpError } from "./apiError";
import i18n, { apiFetch } from "./i18n";

// Matches Subscription.kt on the server
type Subscription = {
  name: string;
  source: string;
  checkpoint: number;
  head: number;
  behind: number;
  parked: number;
  lastError: string | null;
};

type SubscriptionsState =
  | { status: "loading" }
  | { status: "error"; message: string }
  | { status: "loaded"; subscriptions: Subscription[] };

const REFRESH_MS = 1000;

async function fetchSubscriptions(signal: AbortSignal): Promise<Subscription[]> {
  const response = await apiFetch("/admin/subscriptions", { signal });
  if (!response.ok) {
    throw httpError(i18n.t("errors.loadSubscriptions"), response);
  }
  return response.json();
}

// Each context reacts to the others' events through a subscription, which can lag. Refreshing
// every second shows them catch up, such as just after a return or a sale.
export function SubscriptionsTable({ onError }: { onError: (message: string) => void }) {
  const { t } = useTranslation();
  const [state, setState] = useState<SubscriptionsState>({ status: "loading" });

  useEffect(() => {
    const controller = new AbortController();
    let failed = false;

    async function load() {
      try {
        setState({ status: "loaded", subscriptions: await fetchSubscriptions(controller.signal) });
        failed = false;
      } catch (error) {
        // Reported once, rather than every second while the server is unreachable
        if (!controller.signal.aborted && !failed) {
          failed = true;
          setState({ status: "error", message: (error as Error).message });
          onError((error as Error).message);
        }
      }
    }

    void load();
    const timer = setInterval(() => void load(), REFRESH_MS);
    return () => {
      clearInterval(timer);
      controller.abort();
    };
  }, [i18n.language]);

  if (state.status === "loading") {
    return <p>{t("loading")}</p>;
  }
  if (state.status === "error") {
    return <p>{state.message}</p>;
  }

  return (
    <div className="scrollable">
      <p>{t("admin.subscriptionsIntro")}</p>
      <table>
        <thead>
          <tr>
            <th scope="col">{t("admin.subscription")}</th>
            <th scope="col">{t("admin.source")}</th>
            <th scope="col" className="number">{t("admin.handled")}</th>
            <th scope="col" className="number">{t("admin.behind")}</th>
            <th scope="col" className="number">{t("admin.parked")}</th>
            <th scope="col">{t("admin.lastError")}</th>
          </tr>
        </thead>
        <tbody>
          {state.subscriptions.map((subscription) => (
            <tr key={subscription.name}>
              <td><code>{subscription.name}</code></td>
              <td>{subscription.source}</td>
              <td className="number">{t("admin.handledOf", { checkpoint: subscription.checkpoint, head: subscription.head })}</td>
              <td className="number">{subscription.behind}</td>
              <td className="number">{subscription.parked}</td>
              <td>{subscription.lastError ?? "—"}</td>
            </tr>
          ))}
        </tbody>
      </table>
    </div>
  );
}
