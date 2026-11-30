import { useEffect, useState } from "react";
import i18n from "../../i18n";
import type { Showcase } from "./types";
import { fetchShowcase } from "./showcaseApi";

export type ShowcaseState =
  | { status: "loading" }
  | { status: "error"; message: string }
  | { status: "loaded"; showcase: Showcase };

/**
 * The showcase named `name`, read again when the language changes, since its products' names are
 * in it, and whenever `reload` is called, which rejects if that fails
 */
export function useShowcase(name: string): { state: ShowcaseState; reload: () => Promise<void> } {
  const [state, setState] = useState<ShowcaseState>({ status: "loading" });

  useEffect(() => {
    const controller = new AbortController();

    fetchShowcase(name, controller.signal)
      .then((showcase) => setState({ status: "loaded", showcase }))
      .catch((error: Error) => {
        if (!controller.signal.aborted) {
          setState({ status: "error", message: error.message });
        }
      });

    return () => controller.abort();
  }, [name, i18n.language]);

  async function reload() {
    const showcase = await fetchShowcase(name);
    setState({ status: "loaded", showcase });
  }

  return { state, reload };
}
