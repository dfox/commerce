import type { Page } from "./types";

/** The page showing, where `number` counts from 1 */
export type PagesState<T> =
  | { status: "loading" }
  | { status: "error"; message: string }
  | { status: "loaded"; items: T[]; next: string | null; number: number };

/** A list shown a page at a time, as the server last sent it */
export type Paging<T> = {
  page: PagesState<T>;
  // Where each page up to the one showing starts, from null for the first, which is the way back
  starts: (string | null)[];
  turning: boolean;
  // The load that began last, which is the only one whose page is shown
  latest: number;
};

/** What happened as the page read the list. Each load is numbered as it begins. */
export type PagingEvent<T> =
  | { type: "LoadStarted"; load: number }
  | { type: "PageLoaded"; load: number; page: Page<T>; starts: (string | null)[] }
  | { type: "LoadFailed"; message: string }
  | { type: "TurnStarted" }
  | { type: "TurnEnded" };

export const initialPaging: Paging<never> = { page: { status: "loading" }, starts: [null], turning: false, latest: 0 };

/**
 * The state after `event`. Two loads can overlap, so a page is shown only if it's from the load
 * that began last, whichever finishes first.
 */
export function applyEvent<T>(state: Paging<T>, event: PagingEvent<T>): Paging<T> {
  switch (event.type) {
    case "LoadStarted":
      return { ...state, latest: event.load };
    case "PageLoaded":
      if (event.load !== state.latest) {
        return state;
      }
      return { ...state, page: { status: "loaded", ...event.page, number: event.starts.length }, starts: event.starts };
    case "LoadFailed":
      return { ...state, page: { status: "error", message: event.message } };
    case "TurnStarted":
      return { ...state, turning: true };
    case "TurnEnded":
      return { ...state, turning: false };
  }
}

/** Where the page after the one showing starts, or null if there's none or a page is turning */
export function nextStarts<T>({ page, starts, turning }: Paging<T>): (string | null)[] | null {
  return page.status === "loaded" && page.next !== null && !turning ? [...starts, page.next] : null;
}

/** Where the page before the one showing starts, or null if it's the first or a page is turning */
export function previousStarts<T>({ starts, turning }: Paging<T>): (string | null)[] | null {
  return starts.length > 1 && !turning ? starts.slice(0, -1) : null;
}
