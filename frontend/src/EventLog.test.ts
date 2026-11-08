import { describe, expect, test } from "vitest";
import { addEvent, type LogEvent } from "./EventLog";

function stockReceived(id: string, createdAt: string, sequenceNumber: number): LogEvent {
  return { type: "StockReceived", id, productId: "p", quantity: 1, createdAt, sequenceNumber };
}

describe("addEvent", () => {
  test("places events newest first by when they happened, then by sequence number", () => {
    const first = stockReceived("inventory:p:1", "2026-01-01T12:00:00Z", 1);
    const second = stockReceived("inventory:p:2", "2026-01-01T12:00:00Z", 2);
    const later = stockReceived("inventory:p:3", "2026-01-01T12:00:01Z", 3);

    const events = [later, first, second].reduce(addEvent, [] as LogEvent[]);

    expect(events.map(({ id }) => id)).toEqual([later.id, second.id, first.id]);
  });

  test("ignores an event it already has, as a reconnect replays them", () => {
    const event = stockReceived("inventory:p:1", "2026-01-01T12:00:00Z", 1);
    const events = addEvent([], event);

    expect(addEvent(events, { ...event })).toBe(events);
  });

  test("keeps only the newest 500", () => {
    const events = Array.from({ length: 501 }, (_, index) =>
      stockReceived(`inventory:p:${index}`, new Date(Date.UTC(2026, 0, 1, 0, 0, index)).toISOString(), index),
    ).reduce(addEvent, [] as LogEvent[]);

    expect(events).toHaveLength(500);
    expect(events[0].id).toBe("inventory:p:500");
    expect(events.some(({ id }) => id === "inventory:p:0")).toBe(false);
  });
});
