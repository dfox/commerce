import { useEffect, useState } from "react";
import { NUMBER, TABLE, TD, TH } from "../ui/ui";
import { useTranslation } from "react-i18next";
import { EntityLink } from "./EntityLink";
import { openEvents } from "./eventsApi";
import { formatMoney } from "../money";
import type { ConnectionStatus, EventData, LogEvent } from "./types";

const MAX_EVENTS = 500;

// Newest first. Reconnecting replays recent events, and concurrent saves can arrive out
// of order, so events are placed by when they happened rather than when they arrived.
function compareEvents(a: LogEvent, b: LogEvent): number {
  return (
    Date.parse(b.createdAt) - Date.parse(a.createdAt) ||
    b.sequenceNumber - a.sequenceNumber
  );
}

export function addEvent(events: LogEvent[], event: LogEvent): LogEvent[] {
  if (events.some((existing) => existing.id === event.id)) {
    return events;
  }
  return [...events, event].sort(compareEvents).slice(0, MAX_EVENTS);
}

export function EventLog() {
  const { t, i18n } = useTranslation();
  const [events, setEvents] = useState<LogEvent[]>([]);
  const [status, setStatus] = useState<ConnectionStatus>("connecting");

  useEffect(() => {
    const source = openEvents();

    source.onopen = () => setStatus("connected");
    source.onerror = () =>
      setStatus(
        source.readyState === EventSource.CLOSED ? "disconnected" : "connecting",
      );
    source.onmessage = (message: MessageEvent<string>) => {
      const event: LogEvent = { ...JSON.parse(message.data), id: message.lastEventId };
      setEvents((current) => addEvent(current, event));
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

export function EventDetails({ event }: { event: EventData }) {
  const { t } = useTranslation();

  switch (event.type) {
    case "CartCreated":
    case "CartItemRemoved":
    case "CartExpired":
    case "ReservationHeld":
    case "ReservationPinned":
    case "ReservationUnpinned":
    case "ReservationCommitted":
      return null;
    case "CartItemAdded":
      return (
        <EventFields
          fields={[
            [t("eventLog.details.quantity"), event.quantity],
            [t("eventLog.details.productVersion"), event.productVersion],
          ]}
        />
      );
    case "CartItemProductVersionChanged":
      return <EventFields fields={[[t("eventLog.details.productVersion"), event.productVersion]]} />;
    case "CartItemQuantityUpdated":
    case "StockReceived":
    case "StockRemoved":
    case "StockReserved":
    case "StockPinned":
    case "StockUnpinned":
    case "StockCommitted":
      return <EventFields fields={[[t("eventLog.details.quantity"), event.quantity]]} />;
    case "CartCheckoutStarted":
    case "CartCheckoutEnded":
    case "CartCheckedOut":
      return (
        <EventFields fields={[[t("eventLog.details.checkout"), event.checkoutId.slice(0, 8)]]} />
      );
    case "CheckoutStarted":
      return (
        <EventFields
          fields={[
            [t("eventLog.details.checkout"), event.checkoutId.slice(0, 8)],
            [t("eventLog.details.total"), formatMoney(event.total)],
          ]}
        />
      );
    case "CheckoutCompletionBegan":
    case "CheckoutCompletionAbandoned":
    case "CheckoutCompleted":
      return <EventFields fields={[[t("eventLog.details.checkout"), event.checkoutId.slice(0, 8)]]} />;
    case "CheckoutEnded":
      return (
        <EventFields
          fields={[
            [t("eventLog.details.checkout"), event.checkoutId.slice(0, 8)],
            [t("eventLog.details.reason"), t(`eventLog.details.endReasons.${event.reason}`)],
          ]}
        />
      );
    case "StockReleased":
      return (
        <EventFields
          fields={[
            [t("eventLog.details.quantity"), event.quantity],
            [t("eventLog.details.reason"), t(`eventLog.details.reasons.${event.reason}`)],
          ]}
        />
      );
    case "PaymentAuthorized":
    case "PaymentCaptured":
      return (
        <EventFields
          fields={[
            [t("eventLog.details.checkout"), event.reference.slice(0, 8)],
            [t("eventLog.details.amount"), formatMoney(event.amount)],
          ]}
        />
      );
    case "PaymentVoided":
      return (
        <EventFields
          fields={[
            [t("eventLog.details.checkout"), event.reference.slice(0, 8)],
            [t("eventLog.details.authorization"), event.authorizationId.slice(0, 13)],
          ]}
        />
      );
    case "PaymentFailed": {
      // A failure only knows its checkout if it was for one, and its reason if a card was declined
      const fields: [string, string][] = [];
      if (event.reference !== null) {
        fields.push([t("eventLog.details.checkout"), event.reference.slice(0, 8)]);
      }
      fields.push([t("eventLog.details.error"), t(`eventLog.details.paymentErrors.${event.error}`)]);
      if (event.reason !== null) {
        fields.push([t("eventLog.details.reason"), t(`eventLog.details.declineReasons.${event.reason}`)]);
      }
      return <EventFields fields={fields} />;
    }
    case "StockReturned":
      return (
        <EventFields
          fields={[
            [t("eventLog.details.quantity"), event.quantity],
            [t("eventLog.details.restock"), event.restockId.slice(0, 8)],
          ]}
        />
      );
    case "PaymentRefunded":
      return (
        <EventFields
          fields={[
            [t("eventLog.details.return"), event.reference.slice(0, 8)],
            [t("eventLog.details.amount"), formatMoney(event.amount)],
          ]}
        />
      );
    case "ReturnStarted":
    case "ReturnRefunded":
      return (
        <EventFields
          fields={[
            [t("eventLog.details.order"), event.orderId.slice(0, 8)],
            [t("eventLog.details.return"), event.returnId.slice(0, 8)],
            [t("eventLog.details.amount"), formatMoney(event.amount)],
          ]}
        />
      );
    case "ReturnRestocked":
    case "ReturnRefundFailed":
      return (
        <EventFields
          fields={[
            [t("eventLog.details.order"), event.orderId.slice(0, 8)],
            [t("eventLog.details.return"), event.returnId.slice(0, 8)],
          ]}
        />
      );
    case "OrderPlaced":
      return (
        <EventFields
          fields={[
            [t("eventLog.details.order"), event.orderId.slice(0, 8)],
            [t("eventLog.details.total"), formatMoney(event.total)],
          ]}
        />
      );
    case "ProductCreated":
      return (
        <EventFields
          fields={[
            [t("eventLog.details.sku"), event.sku],
            [t("eventLog.details.name"), event.name],
            [t("eventLog.details.price"), formatMoney(event.price)],
          ]}
        />
      );
    case "ProductUpdated":
      return (
        <EventFields
          fields={[
            [t("eventLog.details.name"), event.name],
            [t("eventLog.details.price"), formatMoney(event.price)],
          ]}
        />
      );
    case "ProductPhotoAdded":
    case "ProductPhotoRemoved":
      return <EventFields fields={[[t("eventLog.details.photo"), event.photoId.slice(0, 8)]]} />;
    case "ProductPhotosReordered":
      return <EventFields fields={[[t("eventLog.details.photos"), event.photos.map((photo) => photo.slice(0, 8)).join(", ")]]} />;
    case "ProductJoinedFamily":
      return <EventFields fields={[[t("eventLog.details.family"), event.familyId.slice(0, 8)]]} />;
    case "AttributeCreated":
    case "AttributeRenamed":
      return <EventFields fields={[[t("eventLog.details.name"), event.name]]} />;
    case "ProductFamilyCreated":
    case "ProductFamilyTextUpdated":
      return <EventFields fields={[[t("eventLog.details.name"), event.name]]} />;
    case "ProductFamilyProductAdded":
    case "ProductFamilyValuesChanged":
      return (
        <EventFields
          fields={[
            [t("eventLog.details.product"), event.productId.slice(0, 8)],
            [t("eventLog.details.values"), Object.values(event.values).join(", ")],
          ]}
        />
      );
    case "ProductFamilyAttributesChanged":
      return (
        <EventFields
          fields={[[t("eventLog.details.attributes"), event.attributes.map((attribute) => attribute.slice(0, 8)).join(", ")]]}
        />
      );
    case "ProductFamilyProductRemoved":
      return <EventFields fields={[[t("eventLog.details.product"), event.productId.slice(0, 8)]]} />;
    case "ShowcaseCreated":
      return (
        <EventFields
          fields={[
            [t("eventLog.details.name"), event.name],
            [t("eventLog.details.products"), event.products.map((product) => product.slice(0, 8)).join(", ")],
          ]}
        />
      );
    case "ShowcaseProductAdded":
    case "ShowcaseProductRemoved":
      return <EventFields fields={[[t("eventLog.details.product"), event.productId.slice(0, 8)]]} />;
    case "ShowcaseProductsReordered":
      return <EventFields fields={[[t("eventLog.details.products"), event.products.map((product) => product.slice(0, 8)).join(", ")]]} />;
    case "ReservationRequested":
      return (
        <EventFields
          fields={[
            [t("eventLog.details.holder"), event.holder],
            [t("eventLog.details.lines"), event.lines.length],
          ]}
        />
      );
    case "ReservationReleased":
      return <EventFields fields={[[t("eventLog.details.reason"), t(`eventLog.details.reasons.${event.reason}`)]]} />;
    default: {
      // Assigning to never makes a missing case a compile error, and at runtime this shows an
      // event from a newer server rather than losing it
      const unknown: never = event;
      return <code className="text-xs">{JSON.stringify(unknown)}</code>;
    }
  }
}

function EventFields({ fields }: { fields: [name: string, value: string | number][] }) {
  return (
    <dl className="flex flex-wrap gap-x-4">
      {fields.map(([name, value]) => (
        <div key={name}>
          <dt className="inline text-muted">{name}:</dt> <dd className="inline">{value}</dd>
        </div>
      ))}
    </dl>
  );
}
