import { useState } from "react";
import { ACTIONS, TABLE, TD, TH } from "../ui/ui";
import { useTranslation } from "react-i18next";
import { ActionButton } from "../ui/ActionButton";
import { ShowMore } from "../ui/ShowMore";
import { usePagedList } from "../usePagedList";
import i18n from "../i18n";
import { ActorLabel } from "./ActorLabel";
import { CorrelationLink } from "./CorrelationLink";
import { fetchRecords } from "./eventsApi";
import type { RecordsTarget, TopicRecord } from "./types";

/**
 * The records a correlation ID or an actor led to, a page at a time: one request's or run's oldest
 * first, as it happened, and an actor's newest first. Each record shows as the server's log writes
 * it, under a disclosure, since only a person who needs it reads it.
 */
export function RecordList({ target, onError }: { target: RecordsTarget; onError: (message: string) => void }) {
  const { t } = useTranslation();
  const [reloads, setReloads] = useState(0);
  const list = usePagedList(
    (after: string | null, signal?: AbortSignal) => fetchRecords(target, after, signal),
    reloads,
    onError,
  );
  const { state } = list;

  return (
    <div className="flex min-w-0 flex-col gap-4">
      <div className={ACTIONS}>
        <ActionButton variant="small" onClick={() => setReloads((count) => count + 1)}>{t("records.reload")}</ActionButton>
      </div>
      {state.status === "loading" && <p>{t("loading")}</p>}
      {state.status === "error" && <p>{state.message}</p>}
      {state.status === "loaded" && state.items.length === 0 && <p>{t("records.empty")}</p>}
      {state.status === "loaded" && state.items.length > 0 && (
        <div className="overflow-auto">
          <table className={TABLE}>
            <thead>
              <tr>
                <th scope="col" className={TH}>{t("eventLog.time")}</th>
                <th scope="col" className={TH}>{t("records.log")}</th>
                <th scope="col" className={TH}>{t("eventLog.event")}</th>
                <th scope="col" className={TH}>{t("eventLog.actor.title")}</th>
                {target.kind === "actor" && <th scope="col" className={TH}>{t("eventLog.correlation")}</th>}
                <th scope="col" className={TH}>{t("eventLog.details.title")}</th>
              </tr>
            </thead>
            <tbody>
              {state.items.map((record) => (
                <tr key={`${record.log}/${record.writtenAt}/${record.key}/${record.type}`}>
                  <td className={TD}>{new Date(record.writtenAt).toLocaleString(i18n.language)}</td>
                  <td className={TD}>{record.log}</td>
                  <td className={TD}>
                    <RecordType record={record} />
                  </td>
                  <td className={TD}><ActorLabel actor={record.actor} via={record.via} /></td>
                  {target.kind === "actor" && (
                    <td className={TD}>{record.correlationId !== null && <CorrelationLink id={record.correlationId} />}</td>
                  )}
                  <td className={TD}>
                    <details>
                      <summary className="cursor-pointer text-muted">{t("records.showDetails")}</summary>
                      <pre className="m-0 mt-2 max-w-[60ch] overflow-auto text-xs">{JSON.stringify(record.details, null, 2)}</pre>
                    </details>
                  </td>
                </tr>
              ))}
            </tbody>
          </table>
        </div>
      )}
      <ShowMore list={list} label={t("paging.showMoreRecords")} />
    </div>
  );
}

// A record's type, with how serious it is where it's a refusal or a failure
function RecordType({ record }: { record: TopicRecord }) {
  const { t } = useTranslation();

  switch (record.level) {
    case "INFO":
      return <>{record.type}</>;
    case "WARN":
    case "ERROR":
      return (
        <span className={record.level === "ERROR" ? "text-danger" : undefined}>
          {record.type} <span className="text-xs text-muted">{t(`records.levels.${record.level}`)}</span>
        </span>
      );
  }
}
