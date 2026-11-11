import { useEffect, useState } from "react";
import { useTranslation } from "react-i18next";
import { ActionButton } from "./ActionButton";
import { httpError, responseError } from "./apiError";
import { DeadLettersTable } from "./DeadLettersTable";
import i18n, { apiFetch } from "./i18n";

// Matches Messaging.kt, Subscription.kt and their neighbours on the server
type PartitionProgress = {
  partition: number;
  handled: number;
  end: number;
};

type Subscription = {
  name: string;
  source: string;
  backlog: number;
  deadLetters: number;
  lastError: string | null;
  partitions: PartitionProgress[];
};

type Messaging = {
  subscriptions: Subscription[];
};

// Matches ReplayRun.kt on the server
type ReplayRun = {
  replayed: number;
  failed: number;
  skipped: number;
};

type SubscriptionsState =
  | { status: "loading" }
  | { status: "error"; message: string }
  | { status: "loaded"; messaging: Messaging };

const REFRESH_MS = 1000;

async function fetchMessaging(signal: AbortSignal): Promise<Messaging> {
  const response = await apiFetch("/admin/subscriptions", { signal });
  if (!response.ok) {
    throw httpError(i18n.t("errors.loadSubscriptions"), response);
  }
  return response.json();
}

async function replayAll(subscription: string): Promise<ReplayRun> {
  const response = await apiFetch(`/admin/subscriptions/${encodeURIComponent(subscription)}/replay`, {
    method: "POST",
  });
  if (!response.ok) {
    throw await responseError(response, i18n.t("errors.replayAll"));
  }
  return response.json();
}

// Each context's events are saved in its log, and the other contexts react to them through
// subscriptions to that log. A subscription can lag, and refreshing every second shows it catch
// up, such as just after a return or a sale.
export function SubscriptionsTable({ onError }: { onError: (message: string) => void }) {
  const { t } = useTranslation();
  const [state, setState] = useState<SubscriptionsState>({ status: "loading" });
  // Changes whenever the dead letters may have, so their list is read again
  const [deadLettersVersion, setDeadLettersVersion] = useState(0);
  const [notice, setNotice] = useState<string | null>(null);
  const [replaying, setReplaying] = useState(false);

  const waiting =
    state.status === "loaded"
      ? state.messaging.subscriptions.reduce((total, subscription) => total + subscription.deadLetters, 0)
      : 0;
  useEffect(() => setDeadLettersVersion((version) => version + 1), [waiting]);

  useEffect(() => {
    const controller = new AbortController();
    let failed = false;

    async function load() {
      try {
        setState({ status: "loaded", messaging: await fetchMessaging(controller.signal) });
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

  // The list is read again whether or not the replay worked, as after any other action
  async function replayAllFrom(subscription: string) {
    setReplaying(true);
    try {
      const run = await replayAll(subscription);
      setNotice(i18n.t("admin.replayRun", { subscription, ...run }));
    } catch (error) {
      onError((error as Error).message);
    } finally {
      setReplaying(false);
      setDeadLettersVersion((version) => version + 1);
    }
  }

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
        <caption>{t("admin.subscriptions")}</caption>
        <thead>
          <tr>
            <th scope="col">{t("admin.subscription")}</th>
            <th scope="col">{t("admin.source")}</th>
            <th scope="col">{t("admin.handled")}</th>
            <th scope="col" className="number">{t("admin.backlog")}</th>
            <th scope="col" className="number">{t("admin.deadLetters")}</th>
            <th scope="col">{t("admin.lastError")}</th>
          </tr>
        </thead>
        <tbody>
          {state.messaging.subscriptions.map((subscription) => (
            <tr key={subscription.name}>
              <td><code>{subscription.name}</code></td>
              <td>{subscription.source}</td>
              <td>
                {subscription.partitions.map((progress) => (
                  <div key={progress.partition}>{t("admin.partitionProgress", progress)}</div>
                ))}
              </td>
              <td className="number">{subscription.backlog}</td>
              <td className="number">
                {subscription.deadLetters}
                {subscription.deadLetters > 0 && (
                  <div>
                    <ActionButton
                      disabled={replaying}
                      aria-label={t("admin.replayAllLabel", { subscription: subscription.name })}
                      onClick={() => void replayAllFrom(subscription.name)}
                    >
                      {t("admin.replayAll")}
                    </ActionButton>
                  </div>
                )}
              </td>
              <td>{subscription.lastError ?? "—"}</td>
            </tr>
          ))}
        </tbody>
      </table>
      <p role="status">{notice}</p>
      <DeadLettersTable version={deadLettersVersion} onChanged={setNotice} onError={onError} />
    </div>
  );
}
