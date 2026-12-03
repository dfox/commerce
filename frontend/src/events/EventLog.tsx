import { useEffect, useReducer } from "react";
import { NUMBER, TABLE, TD, TH } from "../ui/ui";
import { useTranslation } from "react-i18next";
import { EntityLink } from "./EntityLink";
import { openEvents } from "./eventsApi";
import type { LogEvent } from "./types";
import { applyEvent, initialEventLog } from "./eventLogState";
import { followConnection } from "../connectionState";
import { EventDetails } from "./EventDetails";
import { ActorLabel } from "./ActorLabel";
import { CorrelationLink } from "./CorrelationLink";

export function EventLog() {
  const { t, i18n } = useTranslation();
  const [{ events, status }, dispatch] = useReducer(applyEvent, initialEventLog);

  useEffect(() => {
    const source = openEvents();

    followConnection(source, dispatch);
    source.onmessage = (message: MessageEvent<string>) => {
      const logged: LogEvent = { ...JSON.parse(message.data), id: message.lastEventId };
      dispatch({ type: "EventReceived", logged });
    };

    return () => source.close();
  }, []);

  return (
    <section className="flex flex-col gap-4">
      <p role="status" className="text-xs text-muted">{t(`eventLog.status.${status}`)}</p>
      {events.length === 0 ? (
        <p>{t("eventLog.empty")}</p>
      ) : (
        // On a wide screen it scrolls in the height left under the header, so the stream stays in view
        <div className="overflow-auto lg:max-h-[calc(100dvh-12rem)]" role="log" tabIndex={0}>
          <table className={TABLE}>
            <thead>
              <tr>
                <th scope="col" className={TH}>{t("eventLog.time")}</th>
                <th scope="col" className={TH}>{t("eventLog.event")}</th>
                <th scope="col" className={TH}>{t("eventLog.cart")}</th>
                <th scope="col" className={`${TH} ${NUMBER}`}>{t("eventLog.sequence")}</th>
                <th scope="col" className={TH}>{t("eventLog.product")}</th>
                <th scope="col" className={TH}>{t("eventLog.actor.title")}</th>
                <th scope="col" className={TH}>{t("eventLog.correlation")}</th>
                <th scope="col" className={TH}>{t("eventLog.details.title")}</th>
              </tr>
            </thead>
            <tbody>
              {events.map((event) => (
                <tr key={event.id}>
                  <td className={TD}>{new Date(event.createdAt).toLocaleTimeString(i18n.language)}</td>
                  <td className={TD}>{event.type}</td>
                  <td className={TD}>
                    {"cartId" in event && (
                      <EntityLink target={{ kind: "carts", id: event.cartId }} />
                    )}
                  </td>
                  <td className={`${TD} ${NUMBER}`}>{event.sequenceNumber}</td>
                  <td className={TD}>
                    {"productId" in event && (
                      <EntityLink target={{ kind: "products", id: event.productId }} />
                    )}
                  </td>
                  <td className={TD}><ActorLabel actor={event.actor} via={event.via} /></td>
                  <td className={TD}>{event.correlationId !== null && <CorrelationLink id={event.correlationId} />}</td>
                  <td className={TD}><EventDetails event={event} /></td>
                </tr>
              ))}
            </tbody>
          </table>
        </div>
      )}
    </section>
  );
}
