import { useEffect, useReducer, type DependencyList } from "react";
import { applyEvent, loading, type LoadState } from "./loadState";

/**
 * What `load` gives, read when the page opens and again whenever `deps` change, and whenever
 * `reload` is called, which rejects if that fails. A first read that fails is kept in the state,
 * and passed to `onError` if there is one.
 */
export function useLoad<T>(
  load: (signal?: AbortSignal) => Promise<T>,
  deps: DependencyList,
  onError?: (message: string) => void,
): { state: LoadState<T>; reload: () => Promise<void> } {
  const [state, dispatch] = useReducer(applyEvent<T>, loading);

  useEffect(() => {
    const controller = new AbortController();

    load(controller.signal)
      .then((value) => dispatch({ type: "Loaded", value }))
      .catch((error: Error) => {
        if (!controller.signal.aborted) {
          dispatch({ type: "LoadFailed", message: error.message });
          onError?.(error.message);
        }
      });

    return () => controller.abort();
  }, deps);

  async function reload() {
    dispatch({ type: "Loaded", value: await load() });
  }

  return { state, reload };
}
