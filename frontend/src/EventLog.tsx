import { useEffect, useState } from "react";

const MAX_EVENTS = 500;

const EVENT_TYPES = [
  "CartCreated",
  "CartItemAdded",
  "CartItemQuantityUpdated",
  "CartItemRemoved",
] as const;

type CartEvent = {
  // The SSE event id, unique per cart and sequence number
  id: string;
  type: (typeof EVENT_TYPES)[number];
  cartId: string;
  sequenceNumber: number;
  createdAt: string;
  productId: string | null;
  quantity: number | null;
};

type ConnectionStatus = "connecting" | "connected" | "disconnected";

const STATUS_LABELS: Record<ConnectionStatus, string> = {
  connecting: "Connecting…",
  connected: "Live",
  disconnected: "Disconnected",
};

// Newest first. Reconnecting replays recent events, and concurrent saves can arrive out
// of order, so events are placed by when they happened rather than when they arrived.
function compareEvents(a: CartEvent, b: CartEvent): number {
  return (
    Date.parse(b.createdAt) - Date.parse(a.createdAt) ||
    b.sequenceNumber - a.sequenceNumber
  );
}

function addEvent(events: CartEvent[], event: CartEvent): CartEvent[] {
  if (events.some((existing) => existing.id === event.id)) {
    return events;
  }
  return [...events, event].sort(compareEvents).slice(0, MAX_EVENTS);
}

export function EventLog() {
  const [events, setEvents] = useState<CartEvent[]>([]);
  const [status, setStatus] = useState<ConnectionStatus>("connecting");

  useEffect(() => {
    const source = new EventSource("/events");

    source.onopen = () => setStatus("connected");
    source.onerror = () =>
      setStatus(
        source.readyState === EventSource.CLOSED ? "disconnected" : "connecting",
      );

    const onEvent = (message: MessageEvent<string>) => {
      const event: CartEvent = { ...JSON.parse(message.data), id: message.lastEventId };
      setEvents((current) => addEvent(current, event));
    };
    EVENT_TYPES.forEach((type) => source.addEventListener(type, onEvent));

    return () => source.close();
  }, []);

  return (
    <section>
      <h2>Event log</h2>
      <p role="status" className="event-log-status">{STATUS_LABELS[status]}</p>
      {events.length === 0 ? (
        <p>No events yet.</p>
      ) : (
        <div className="event-log" role="log" tabIndex={0}>
          <table>
            <thead>
              <tr>
                <th scope="col">Time</th>
                <th scope="col">Event</th>
                <th scope="col">Cart</th>
                <th scope="col" className="number">Seq</th>
                <th scope="col">Product</th>
                <th scope="col" className="number">Quantity</th>
              </tr>
            </thead>
            <tbody>
              {events.map((event) => (
                <tr key={event.id}>
                  <td>{new Date(event.createdAt).toLocaleTimeString()}</td>
                  <td>{event.type}</td>
                  <td><ShortId id={event.cartId} /></td>
                  <td className="number">{event.sequenceNumber}</td>
                  <td>{event.productId && <ShortId id={event.productId} />}</td>
                  <td className="number">{event.quantity}</td>
                </tr>
              ))}
            </tbody>
          </table>
        </div>
      )}
    </section>
  );
}

function ShortId({ id }: { id: string }) {
  return <code title={id}>{id.slice(0, 8)}</code>;
}
