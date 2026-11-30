import { useEffect, useRef, useState } from "react";
import i18n from "./i18n";
import { loadPageAt } from "./paging";
import type { Page } from "./types";

export type PagesState<T> =
  | { status: "loading" }
  | { status: "error"; message: string }
  | { status: "loaded"; items: T[]; next: string | null; number: number };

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
  const [state, setState] = useState<PagesState<T>>({ status: "loading" });
  const [turning, setTurning] = useState(false);
  // Where each page up to the one showing starts, from null for the first
  const starts = useRef<(string | null)[]>([null]);
  // The list that those pages are of
  const shownFor = useRef({ query, language: i18n.language });
  // Counts loads, so that only the one that began last is shown, whichever finishes first
  const generation = useRef(0);

  async function load(at: (string | null)[], signal?: AbortSignal) {
    generation.current += 1;
    const started = generation.current;
    const loaded = await loadPageAt((after) => fetchPage(after, signal), at);
    if (generation.current !== started) {
      return;
    }
    starts.current = loaded.starts;
    setState({ status: "loaded", ...loaded.page, number: loaded.starts.length });
  }

  useEffect(() => {
    const controller = new AbortController();
    if (shownFor.current.query !== query || shownFor.current.language !== i18n.language) {
      shownFor.current = { query, language: i18n.language };
      starts.current = [null];
    }

    load(starts.current, controller.signal).catch((error: Error) => {
      if (!controller.signal.aborted) {
        setState({ status: "error", message: error.message });
        onError(error.message);
      }
    });

    return () => controller.abort();
  }, [version, i18n.language, query]);

  // A page that fails to load leaves the one showing in place
  function turnTo(at: (string | null)[]) {
    setTurning(true);
    load(at)
      .catch((error: Error) => onError(error.message))
      .finally(() => setTurning(false));
  }

  function next() {
    if (state.status === "loaded" && state.next !== null && !turning) {
      turnTo([...starts.current, state.next]);
    }
  }

  function previous() {
    if (starts.current.length > 1 && !turning) {
      turnTo(starts.current.slice(0, -1));
    }
  }

  return { state, next, previous, turning, reload: () => load(starts.current) };
}
