import { pickedKey } from "../search/facets";
import { usePages, type Pages } from "../../usePages";
import type { Picked } from "../search/types";
import type { Listing } from "./types";
import { fetchProducts } from "./productApi";

// Changing the version reloads the products, because their availability may have changed
export function useProducts(
  version: number,
  query: string,
  picked: Picked,
  onError: (message: string) => void,
): Pages<Listing> {
  // Different picks make a different list, as a different query does, so either starts it again
  const list = `${query}\n${pickedKey(picked)}`;
  return usePages((after, signal) => fetchProducts(after, query, picked, signal), version, onError, list);
}
