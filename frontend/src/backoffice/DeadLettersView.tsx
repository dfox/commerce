import { useEffect, useReducer, useState } from "react";
import { NUMBER, TABLE, TD, TH } from "../ui/ui";
import { useTranslation } from "react-i18next";
import { ActionButton } from "../ui/ActionButton";
import { DeadLettersTable } from "./DeadLettersTable";
import type { Subscription } from "./types";
import { fetchSubscriptions, replayDeadLetters } from "./backofficeApi";
import i18n from "../i18n";
import { applyEvent, loading } from "../loadState";
import { useAction } from "../useAction";

// A dead letter is rare, so a few seconds late is soon enough to see one
const REFRESH_MS = 5000;

// The records a subscription gave up on, which wait for a person to replay or dismiss them. Each
// subscription with some waiting can have them all replayed at once, and each one can be dealt
// with on its own in the list below.
export function DeadLettersView({ onError }: { onError: (message: string) => void }) {
  const { t } = useTranslation();
  const [state, dispatch] = useReducer(applyEvent<Subscription[]>, loading);
  // Changes whenever the dead letters may have, so their list is read again
  const [deadLettersVersion, setDeadLettersVersion] = useState(0);
  const [notice, setNotice] = useState<string | null>(null);
  // The list is read again whether or not the replay worked, as after any other action
  const replay = useAction(onError, async () => setDeadLettersVersion((version) => version + 1));

  const waiting =
    state.status === "loaded"
      ? state.value.reduce((total, subscription) => total + subscription.deadLetters, 0)
      : 0;
  useEffect(() => setDeadLettersVersion((version) => version + 1), [waiting]);

  useEffect(() => {
    const controller = new AbortController();
    let failed = false;

    async function load() {
      try {
        dispatch({ type: "Loaded", value: await fetchSubscriptions(controller.signal) });
        failed = false;
      } catch (error) {
        // Reported once, rather than on every refresh while the server is unreachable
        if (!controller.signal.aborted && !failed) {
          failed = true;
          dispatch({ type: "LoadFailed", message: (error as Error).message });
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

  function replayAllFrom(subscription: string) {
    void replay.run(async () => {
      const result = await replayDeadLetters(subscription);
      setNotice(i18n.t("admin.replayRun", { subscription, ...result }));
    });
  }

  if (state.status === "loading") {
    return <p>{t("loading")}</p>;
  }
  if (state.status === "error") {
    return <p>{state.message}</p>;
  }

  const withDeadLetters = state.value.filter((subscription) => subscription.deadLetters > 0);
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
                    disabled={replay.running}
                    aria-label={t("admin.replayAllLabel", { subscription: subscription.name })}
                    onClick={() => replayAllFrom(subscription.name)}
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
