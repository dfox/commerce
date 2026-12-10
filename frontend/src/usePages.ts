import { useEffect, useReducer, useRef } from "react";
import i18n from "./i18n";
import { loadPageAt } from "./paging";
import { applyEvent, initialPaging, nextStarts, previousStarts, type PagesState } from "./pagesState";
import type { Page } from "./types";

export type Pages<T> = {
  /** The page showing, where `number` counts from 1 */
  state: PagesState<T>;
  /** Shows the page after this one */
  next: () => void;
  /** Shows the page before this one */
  previous: () => void;
  turning: boolean;
  /** Reads the page showing again, and rejects if that fails */
  reload: () => Promise<void>;
};

/**
 * A list read from the server and shown one page at a time. The server only knows where the next
 * page starts, so the way back is kept here, as where each page up to this one started. The page
 * showing is read again whenever `version` changes, so the server stays the source of truth
 * without the user losing their place. A new `query`, which `fetchPage` searches for, is another
 * list, and so is the same one in another language, since it's ordered by name, so either goes
 * back to the first page.
 */
export function usePages<T>(
  fetchPage: (after: string | null, signal?: AbortSignal) => Promise<Page<T>>,
  version: number,
  onError: (message: string) => void,
  query = "",
): Pages<T> {
  const [state, dispatch] = useReducer(applyEvent<T>, initialPaging);
  // The list that the pages showing are of
  const shownFor = useRef({ query, language: i18n.language });
  // Numbers each load as it begins
  const loads = useRef(0);
  // Where the pages showing start, as of the latest render, which an action that started before a
  // page was turned reloads after it
  const shownStarts = useRef(state.starts);
  useEffect(() => {
    shownStarts.current = state.starts;
  });

  async function load(at: (string | null)[], signal?: AbortSignal) {
    loads.current += 1;
    const started = loads.current;
    dispatch({ type: "LoadStarted", load: started });
    const loaded = await loadPageAt((after) => fetchPage(after, signal), at);
    dispatch({ type: "PageLoaded", load: started, ...loaded });
  }

  useEffect(() => {
    const controller = new AbortController();
    const sameList = shownFor.current.query === query && shownFor.current.language === i18n.language;
    shownFor.current = { query, language: i18n.language };

    load(sameList ? state.starts : [null], controller.signal).catch((error: Error) => {
      if (!controller.signal.aborted) {
        dispatch({ type: "LoadFailed", message: error.message });
        onError(error.message);
      }
    });

    return () => controller.abort();
  }, [version, i18n.language, query]);

  // A page that fails to load leaves the one showing in place
  function turnTo(at: (string | null)[] | null) {
    if (at === null) {
      return;
    }
    dispatch({ type: "TurnStarted" });
    load(at)
      .catch((error: Error) => onError(error.message))
      .finally(() => dispatch({ type: "TurnEnded" }));
  }

  return {
    state: state.page,
    next: () => turnTo(nextStarts(state)),
    previous: () => turnTo(previousStarts(state)),
    turning: state.turning,
    reload: () => load(shownStarts.current),
  };
}
