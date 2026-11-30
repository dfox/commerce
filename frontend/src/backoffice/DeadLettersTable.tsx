import { useState, type FormEvent } from "react";
import { ACTIONS, HEADING, INPUT, LABEL, TABLE, TD, TH } from "../ui/ui";
import { useTranslation } from "react-i18next";
import { ActionButton, buttonClass } from "../ui/ActionButton";
import { httpError, responseError } from "../apiError";
import i18n, { apiFetch } from "../i18n";
import { pagePath, type Page } from "../paging";
import { ShowMore } from "../ui/ShowMore";
import { usePagedList } from "../usePagedList";

// Matches DeadLetter.kt on the server. A waiting one is all this list shows.
type DeadLetter = {
  id: string;
  subscription: string;
  source: string;
  position: string;
  key: string;
  // Null when the record couldn't be read
  eventType: string | null;
  reason: string;
  attempts: number;
  failedReplays: number;
  deadLetteredAt: string;
};

async function fetchDeadLetters(after: string | null, signal?: AbortSignal): Promise<Page<DeadLetter>> {
  const response = await apiFetch(pagePath("/admin/dead-letters", after), { signal });
  if (!response.ok) {
    throw httpError(i18n.t("errors.loadDeadLetters"), response);
  }
  return response.json();
}

async function replay(id: string): Promise<void> {
  const response = await apiFetch(`/admin/dead-letters/${id}/replay`, { method: "POST" });
  if (!response.ok) {
    throw await responseError(response, i18n.t("errors.replayDeadLetter"));
  }
}

async function dismiss(id: string, reason: string): Promise<void> {
  const response = await apiFetch(`/admin/dead-letters/${id}/dismiss`, {
    method: "POST",
    headers: { "Content-Type": "application/json" },
    body: JSON.stringify({ reason }),
  });
  if (!response.ok) {
    throw await responseError(response, i18n.t("errors.dismissDeadLetter"));
  }
}

// Changing the version reloads the list, such as when the subscriptions count a new one. Nothing
// is replayed without a person choosing to, since a record that failed ten times would most
// likely fail again.
export function DeadLettersTable({
  version,
  onChanged,
  onError,
}: {
  version: number;
  onChanged: (notice: string) => void;
  onError: (message: string) => void;
}) {
  const { t } = useTranslation();
  const list = usePagedList(fetchDeadLetters, version, onError);
  const { state } = list;
  const [dismissingId, setDismissingId] = useState<string | null>(null);
  const [updating, setUpdating] = useState(false);

  // The row's buttons go away with it, so focus moves to the list's heading
  function focusHeading() {
    requestAnimationFrame(() => document.getElementById("dead-letters-heading")?.focus());
  }

  // Reloads whether or not it worked, as after any other action
  async function act(action: () => Promise<void>, notice: string) {
    setUpdating(true);
    try {
      await action();
      setDismissingId(null);
      focusHeading();
      onChanged(notice);
    } catch (error) {
      onError((error as Error).message);
    } finally {
      setUpdating(false);
      list.reload().catch((error: Error) => onError(error.message));
    }
  }

  if (state.status === "loading") {
    return <p>{t("loading")}</p>;
  }
  if (state.status === "error") {
    return <p>{state.message}</p>;
  }

  return (
    <div className="flex flex-col gap-4 overflow-x-auto">
      <h3 id="dead-letters-heading" tabIndex={-1} className={HEADING}>{t("admin.deadLettersTitle")}</h3>
      <p className="m-0 max-w-prose text-muted">{t("admin.deadLettersIntro")}</p>
      {state.items.length === 0 ? (
        <p>{t("admin.noDeadLetters")}</p>
      ) : (
        <table className={TABLE}>
          <thead>
            <tr>
              <th scope="col" className={TH}>{t("admin.deadLetteredAt")}</th>
              <th scope="col" className={TH}>{t("admin.subscription")}</th>
              <th scope="col" className={TH}>{t("admin.record")}</th>
              <th scope="col" className={TH}>{t("admin.whyItFailed")}</th>
              <th scope="col" className={TH}><span className="sr-only">{t("products.actions")}</span></th>
            </tr>
          </thead>
          <tbody>
            {state.items.map((deadLetter) => {
              const shortId = deadLetter.id.slice(0, 8);
              return (
                <tr key={deadLetter.id}>
                  <td className={TD}>
                    {new Date(deadLetter.deadLetteredAt).toLocaleString(i18n.language)}
                    <div><code title={deadLetter.id}>{shortId}</code></div>
                  </td>
                  <td className={TD}><code>{deadLetter.subscription}</code></td>
                  <td className={TD}>
                    <div>{deadLetter.eventType ?? t("admin.unreadableRecord")}</div>
                    <div>{t("admin.recordAt", deadLetter)}</div>
                  </td>
                  <td className={TD}>
                    <div>{deadLetter.reason}</div>
                    <div>{t("admin.attempts", { count: deadLetter.attempts })}</div>
                    {deadLetter.failedReplays > 0 && (
                      <div>{t("admin.failedReplays", { count: deadLetter.failedReplays })}</div>
                    )}
                  </td>
                  <td className={TD}>
                    {dismissingId === deadLetter.id ? (
                      <DismissForm
                        id={shortId}
                        disabled={updating}
                        onCancel={() => {
                          setDismissingId(null);
                          requestAnimationFrame(() => document.getElementById(`dismiss-${deadLetter.id}`)?.focus());
                        }}
                        onSubmit={(reason) =>
                          void act(
                            () => dismiss(deadLetter.id, reason),
                            t("admin.deadLetterDismissed", { id: shortId }),
                          )
                        }
                      />
                    ) : (
                      <div className={ACTIONS}>
                        <ActionButton
                          variant="small"
                          disabled={updating}
                          aria-label={t("admin.replayLabel", { id: shortId })}
                          onClick={() =>
                            void act(() => replay(deadLetter.id), t("admin.deadLetterReplayed", { id: shortId }))
                          }
                        >
                          {t("admin.replay")}
                        </ActionButton>
                        <ActionButton
                          variant="small"
                          id={`dismiss-${deadLetter.id}`}
                          disabled={updating}
                          aria-label={t("admin.dismissLabel", { id: shortId })}
                          onClick={() => setDismissingId(deadLetter.id)}
                        >
                          {t("admin.dismiss")}
                        </ActionButton>
                      </div>
                    )}
                  </td>
                </tr>
              );
            })}
          </tbody>
        </table>
      )}
      <ShowMore list={list} label={t("paging.showMoreDeadLetters")} />
    </div>
  );
}

// The reason is checked by the server, which says what's wrong with it
function DismissForm({
  id,
  disabled,
  onCancel,
  onSubmit,
}: {
  id: string;
  disabled: boolean;
  onCancel: () => void;
  onSubmit: (reason: string) => void;
}) {
  const { t } = useTranslation();
  const [reason, setReason] = useState("");

  function submit(event: FormEvent) {
    event.preventDefault();
    if (!disabled) {
      onSubmit(reason);
    }
  }

  return (
    <form className="flex flex-col gap-3 py-2" onSubmit={submit} aria-label={t("admin.dismissLabel", { id })}>
      <label className={LABEL}>
        {t("admin.dismissalReason")}
        {/* The form replaces the button that opened it, so focus moves into it */}
        <input className={INPUT} autoFocus value={reason} onChange={(event) => setReason(event.target.value)} />
      </label>
      <div className={ACTIONS}>
        <button type="submit" className={buttonClass("primary")} aria-disabled={disabled}>
          {t("admin.dismiss")}
        </button>
        <ActionButton variant="small" disabled={disabled} onClick={onCancel}>
          {t("admin.cancelDismiss")}
        </ActionButton>
      </div>
    </form>
  );
}
