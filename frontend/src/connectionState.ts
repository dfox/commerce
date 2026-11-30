import type { ConnectionStatus } from "./types";

/** What happened to a stream's connection to the server */
export type ConnectionEvent =
  | { type: "Connected" }
  // A stream that's closed won't connect again by itself, where one that isn't is trying to
  | { type: "ConnectionLost"; closed: boolean };

/** How the stream is after `event` */
export function statusAfter(event: ConnectionEvent): ConnectionStatus {
  switch (event.type) {
    case "Connected":
      return "connected";
    case "ConnectionLost":
      return event.closed ? "disconnected" : "connecting";
  }
}

/** Dispatches what happens to `source`'s connection, for its page's reducer to apply */
export function followConnection(source: EventSource, dispatch: (event: ConnectionEvent) => void) {
  source.onopen = () => dispatch({ type: "Connected" });
  source.onerror = () => dispatch({ type: "ConnectionLost", closed: source.readyState === EventSource.CLOSED });
}
