/** One thing read from the server, as it last arrived */
export type LoadState<T> =
  | { status: "loading" }
  | { status: "error"; message: string }
  | { status: "loaded"; value: T };

/** What happened when the page read it */
export type LoadEvent<T> =
  | { type: "Loaded"; value: T }
  | { type: "LoadFailed"; message: string };

export const loading: LoadState<never> = { status: "loading" };

/**
 * The state after `event`. Nothing goes back to loading, so what was read last stays until the
 * next read arrives, and the page doesn't jump while it loads.
 */
export function applyEvent<T>(_state: LoadState<T>, event: LoadEvent<T>): LoadState<T> {
  switch (event.type) {
    case "Loaded":
      return { status: "loaded", value: event.value };
    case "LoadFailed":
      return { status: "error", message: event.message };
  }
}
