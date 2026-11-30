import { statusAfter, type ConnectionEvent } from "../connectionState";
import type { ConnectionStatus } from "../types";
import type { LogEvent } from "./types";

/** The events the stream has sent, newest first, and how the stream is */
export type EventLogState = { events: LogEvent[]; status: ConnectionStatus };

/** What happened to the stream of events */
export type EventLogEvent = ConnectionEvent | { type: "EventReceived"; logged: LogEvent };

export const initialEventLog: EventLogState = { events: [], status: "connecting" };

export function applyEvent(state: EventLogState, event: EventLogEvent): EventLogState {
  switch (event.type) {
    case "Connected":
    case "ConnectionLost":
      return { ...state, status: statusAfter(event) };
    case "EventReceived":
      return { ...state, events: addEvent(state.events, event.logged) };
  }
}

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
