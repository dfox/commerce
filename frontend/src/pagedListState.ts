import type { Page } from "./types";

export type PagedState<T> =
  | { status: "loading" }
  | { status: "error"; message: string }
  | { status: "loaded"; items: T[]; next: string | null };

/** A list read a page at a time and shown as far as it was asked for, as the server last sent it */
export type PagedListState<T> = {
  list: PagedState<T>;
  loadingMore: boolean;
  // The read of the list from its first page that began last, which is the only one shown
  latest: number;
};

/** What happened as the page read the list. Each read from the first page is numbered as it begins. */
export type PagedListEvent<T> =
  | { type: "LoadStarted"; load: number }
  | { type: "ListLoaded"; load: number; page: Page<T> }
  | { type: "LoadFailed"; message: string }
  | { type: "MoreStarted" }
  // The page after the list, asked for while `load` was the latest
  | { type: "MoreLoaded"; load: number; page: Page<T> }
  | { type: "MoreEnded" };

export const initialPagedList: PagedListState<never> = { list: { status: "loading" }, loadingMore: false, latest: 0 };

/**
 * The state after `event`. Reads of the list can overlap, so it's the one that began last that
 * shows, whichever finishes first, and a page asked for before a read isn't added to the list
 * that replaced it.
 */
export function applyEvent<T>(state: PagedListState<T>, event: PagedListEvent<T>): PagedListState<T> {
  switch (event.type) {
    case "LoadStarted":
      return { ...state, latest: event.load };
    case "ListLoaded":
      return event.load === state.latest ? { ...state, list: { status: "loaded", ...event.page } } : state;
    case "LoadFailed":
      return { ...state, list: { status: "error", message: event.message } };
    case "MoreStarted":
      return { ...state, loadingMore: true };
    case "MoreLoaded":
      if (event.load !== state.latest || state.list.status !== "loaded") {
        return state;
      }
      return { ...state, list: { status: "loaded", items: [...state.list.items, ...event.page.items], next: event.page.next } };
    case "MoreEnded":
      return { ...state, loadingMore: false };
  }
}

/** How many items are showing, which reading the list again reads back to */
export function shownCount<T>({ list }: PagedListState<T>): number {
  return list.status === "loaded" ? list.items.length : 0;
}
