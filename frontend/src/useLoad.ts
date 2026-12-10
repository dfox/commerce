import { useEffect, useReducer, useRef, type DependencyList } from "react";
import { applyEvent, loading, type LoadState } from "./loadState";

/**
 * What `load` gives, read when the page opens and again whenever `deps` change, and whenever
 * `reload` is called, which rejects if that fails. A first read that fails is kept in the state,
 * and passed to `onError` if there is one. Only the latest read is shown, so a slow one can't
 * arrive after a newer one and put back what it read.
 */
export function useLoad<T>(
  load: (signal?: AbortSignal) => Promise<T>,
  deps: DependencyList,
  onError?: (message: string) => void,
): { state: LoadState<T>; reload: () => Promise<void> } {
  const [state, dispatch] = useReducer(applyEvent<T>, loading);
  // Numbers each read as it begins
  const reads = useRef(0);
  // The latest render's load, since an action that started earlier reloads after the page moved on,
  // such as to another product
  const latestLoad = useRef(load);
  useEffect(() => {
    latestLoad.current = load;
  });

  useEffect(() => {
    const controller = new AbortController();
    reads.current += 1;
    const read = reads.current;

    load(controller.signal)
      .then((value) => {
        if (read === reads.current) {
          dispatch({ type: "Loaded", value });
        }
      })
      .catch((error: Error) => {
        if (!controller.signal.aborted) {
          if (read === reads.current) {
            dispatch({ type: "LoadFailed", message: error.message });
          }
          onError?.(error.message);
        }
      });

    return () => controller.abort();
  }, deps);

  async function reload() {
    reads.current += 1;
    const read = reads.current;
    const value = await latestLoad.current();
    if (read === reads.current) {
      dispatch({ type: "Loaded", value });
    }
  }

  return { state, reload };
}
