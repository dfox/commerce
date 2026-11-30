import { pickedKey } from "./facets";
import i18n from "../../i18n";
import type { LoadState } from "../../loadState";
import { useLoad } from "../../useLoad";
import type { Facet, Picked } from "./types";
import { fetchFacets } from "./searchApi";

export type FacetsState = LoadState<Facet[]>;

/**
 * The attributes the products that `query` finds can be narrowed by, read again when the query,
 * the picks or the language change. The facets read last stay until the new ones arrive, so the
 * boxes don't jump while they load.
 */
export function useFacets(query: string, picked: Picked, onError: (message: string) => void): FacetsState {
  return useLoad((signal) => fetchFacets(query, picked, signal), [query, pickedKey(picked), i18n.language], onError).state;
}
