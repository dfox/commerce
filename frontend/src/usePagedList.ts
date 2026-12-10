import { useEffect, useReducer, useRef } from "react";
import i18n from "./i18n";
import { loadPages } from "./paging";
import { applyEvent, initialPagedList, shownCount, type PagedState } from "./pagedListState";
import type { Page } from "./types";

export type PagedList<T> = {
  state: PagedState<T>;
  /** Adds the next page to the end of the list */
  showMore: () => void;
  loadingMore: boolean;
  /** Reads the list again as far as it was showing, and rejects if that fails */
  reload: () => Promise<void>;
};

/**
 * A list read from the server a page at a time. It's read again whenever `version` or the
 * language changes, as far as it was showing, so the server stays the source of truth without
 * the user losing their place. A new `query`, which `fetchPage` searches for, is another list,
 * so it's read from the first page.
 */
export function usePagedList<T>(
  fetchPage: (after: string | null, signal?: AbortSignal) => Promise<Page<T>>,
  version: number,
  onError: (message: string) => void,
  query = "",
): PagedList<T> {
  const [state, dispatch] = useReducer(applyEvent<T>, initialPagedList);
  // The query that the items showing were found by
  const shownFor = useRef(query);
  // Numbers each read from the first page as it begins
  const loads = useRef(0);
  // How many items are showing, as of the latest render, which an action that started before
  // "Show more" was pressed reloads after it
  const shown = useRef(shownCount(state));
  useEffect(() => {
    shown.current = shownCount(state);
  });

  async function load(count: number, signal?: AbortSignal) {
    loads.current += 1;
    const started = loads.current;
    dispatch({ type: "LoadStarted", load: started });
    const page = await loadPages((after) => fetchPage(after, signal), count);
    dispatch({ type: "ListLoaded", load: started, page });
  }

  useEffect(() => {
    const controller = new AbortController();
    const sameList = shownFor.current === query;
    shownFor.current = query;

    load(sameList ? shownCount(state) : 0, controller.signal).catch((error: Error) => {
      if (!controller.signal.aborted) {
        dispatch({ type: "LoadFailed", message: error.message });
        onError(error.message);
      }
    });

    return () => controller.abort();
  }, [version, i18n.language, query]);

  function showMore() {
    const { list, loadingMore } = state;
    if (list.status !== "loaded" || list.next === null || loadingMore) {
      return;
    }
    const asked = loads.current;
    dispatch({ type: "MoreStarted" });
    fetchPage(list.next)
      .then((page) => dispatch({ type: "MoreLoaded", load: asked, page }))
      .catch((error: Error) => onError(error.message))
      .finally(() => dispatch({ type: "MoreEnded" }));
  }

  return { state: state.list, showMore, loadingMore: state.loadingMore, reload: () => load(shown.current) };
}
