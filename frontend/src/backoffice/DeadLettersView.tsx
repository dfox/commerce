import { useEffect, useState } from "react";
import { NUMBER, TABLE, TD, TH } from "../ui/ui";
import { useTranslation } from "react-i18next";
import { ActionButton } from "../ui/ActionButton";
import { httpError, responseError } from "../apiError";
import { DeadLettersTable } from "./DeadLettersTable";
import i18n, { apiFetch } from "../i18n";

// Matches Messaging.kt and Subscription.kt on the server, of which only the dead letters are read
// here. How far each subscription has got is shown in Grafana, with everything else that lags.
type Subscription = {
  name: string;
  deadLetters: number;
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

type CountsState =
  | { status: "loading" }
  | { status: "error"; message: string }
  | { status: "loaded"; subscriptions: Subscription[] };

// A dead letter is rare, so a few seconds late is soon enough to see one
const REFRESH_MS = 5000;

async function fetchCounts(signal: AbortSignal): Promise<Subscription[]> {
  const response = await apiFetch("/admin/subscriptions", { signal });
  if (!response.ok) {
    throw httpError(i18n.t("errors.loadDeadLetterCounts"), response);
  }
  const messaging: Messaging = await response.json();
  return messaging.subscriptions;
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

// The records a subscription gave up on, which wait for a person to replay or dismiss them. Each
// subscription with some waiting can have them all replayed at once, and each one can be dealt
// with on its own in the list below.
export function DeadLettersView({ onError }: { onError: (message: string) => void }) {
  const { t } = useTranslation();
  const [state, setState] = useState<CountsState>({ status: "loading" });
  // Changes whenever the dead letters may have, so their list is read again
  const [deadLettersVersion, setDeadLettersVersion] = useState(0);
  const [notice, setNotice] = useState<string | null>(null);
  const [replaying, setReplaying] = useState(false);

  const waiting =
    state.status === "loaded"
      ? state.subscriptions.reduce((total, subscription) => total + subscription.deadLetters, 0)
      : 0;
  useEffect(() => setDeadLettersVersion((version) => version + 1), [waiting]);

  useEffect(() => {
    const controller = new AbortController();
    let failed = false;

    async function load() {
      try {
        setState({ status: "loaded", subscriptions: await fetchCounts(controller.signal) });
        failed = false;
      } catch (error) {
        // Reported once, rather than on every refresh while the server is unreachable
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

  const withDeadLetters = state.subscriptions.filter((subscription) => subscription.deadLetters > 0);
  return (
    <div className="flex flex-col gap-6 overflow-x-auto">
      <p className="m-0 max-w-prose text-muted">{t("admin.lagInGrafana")}</p>
      {withDeadLetters.length > 0 && (
        <table className={TABLE}>
          <caption>{t("admin.deadLettersBySubscription")}</caption>
          <thead>
            <tr>
              <th scope="col" className={TH}>{t("admin.subscription")}</th>
              <th scope="col" className={`${TH} ${NUMBER}`}>{t("admin.waiting")}</th>
              <th scope="col" className={TH}><span className="sr-only">{t("products.actions")}</span></th>
            </tr>
          </thead>
          <tbody>
            {withDeadLetters.map((subscription) => (
              <tr key={subscription.name}>
                <td className={TD}><code>{subscription.name}</code></td>
                <td className={`${TD} ${NUMBER}`}>{subscription.deadLetters}</td>
                <td className={TD}>
                  <ActionButton
                    variant="small"
                    disabled={replaying}
                    aria-label={t("admin.replayAllLabel", { subscription: subscription.name })}
                    onClick={() => void replayAllFrom(subscription.name)}
                  >
                    {t("admin.replayAll")}
                  </ActionButton>
                </td>
              </tr>
            ))}
          </tbody>
        </table>
      )}
      <p role="status">{notice}</p>
      <DeadLettersTable version={deadLettersVersion} onChanged={setNotice} onError={onError} />
    </div>
  );
}
