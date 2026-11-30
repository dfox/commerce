import { useEffect, useState } from "react";
import { pickedKey } from "./facets";
import i18n from "../../i18n";
import type { Facet, Picked } from "./types";
import { fetchFacets } from "./searchApi";

export type FacetsState =
  | { status: "loading" }
  | { status: "error"; message: string }
  | { status: "loaded"; facets: Facet[] };

/**
 * The attributes the products that `query` finds can be narrowed by, read again when the query,
 * the picks or the language change. The facets read last stay until the new ones arrive, so the
 * boxes don't jump while they load.
 */
export function useFacets(query: string, picked: Picked, onError: (message: string) => void): FacetsState {
  const [state, setState] = useState<FacetsState>({ status: "loading" });
  const key = pickedKey(picked);

  useEffect(() => {
    const controller = new AbortController();

    fetchFacets(query, picked, controller.signal)
      .then((facets) => setState({ status: "loaded", facets }))
      .catch((error: Error) => {
        if (!controller.signal.aborted) {
          setState({ status: "error", message: error.message });
          onError(error.message);
        }
      });

    return () => controller.abort();
  }, [query, key, i18n.language]);

  return state;
}
