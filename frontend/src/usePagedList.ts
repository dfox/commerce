import { useEffect, useRef, useState } from "react";
import i18n from "./i18n";
import { loadPages, type Page } from "./paging";

export type PagedState<T> =
  | { status: "loading" }
  | { status: "error"; message: string }
  | { status: "loaded"; items: T[]; next: string | null };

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
 * the user losing their place.
 */
export function usePagedList<T>(
  fetchPage: (after: string | null, signal?: AbortSignal) => Promise<Page<T>>,
  version: number,
  onError: (message: string) => void,
): PagedList<T> {
  const [state, setState] = useState<PagedState<T>>({ status: "loading" });
  const [loadingMore, setLoadingMore] = useState(false);
  // How many items are showing, which a reload reads back to
  const shown = useRef(0);
  // Counts reloads, so that a page asked for before one isn't added to the list that replaced it
  const generation = useRef(0);

  async function load(signal?: AbortSignal) {
    generation.current += 1;
    const started = generation.current;
    const page = await loadPages((after) => fetchPage(after, signal), shown.current);
    // Another reload began meanwhile, and the list it reads is newer, whichever finishes first
    if (generation.current !== started) {
      return;
    }
    shown.current = page.items.length;
    setState({ status: "loaded", ...page });
  }

  useEffect(() => {
    const controller = new AbortController();

    load(controller.signal).catch((error: Error) => {
      if (!controller.signal.aborted) {
        setState({ status: "error", message: error.message });
        onError(error.message);
      }
    });

    return () => controller.abort();
  }, [version, i18n.language]);

  function showMore() {
    if (state.status !== "loaded" || state.next === null || loadingMore) {
      return;
    }
    const { items, next } = state;
    const started = generation.current;
    setLoadingMore(true);
    fetchPage(next)
      .then((page) => {
        if (generation.current === started) {
          shown.current = items.length + page.items.length;
          setState({ status: "loaded", items: [...items, ...page.items], next: page.next });
        }
      })
      .catch((error: Error) => onError(error.message))
      .finally(() => setLoadingMore(false));
  }

  return { state, showMore, loadingMore, reload: () => load() };
}
