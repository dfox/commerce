import i18n from "../../i18n";
import type { LoadState } from "../../loadState";
import { useLoad } from "../../useLoad";
import type { Showcase } from "./types";
import { fetchShowcase } from "./showcaseApi";

export type ShowcaseState = LoadState<Showcase>;

/**
 * The showcase named `name`, read again when the language changes, since its products' names are
 * in it, and whenever `reload` is called, which rejects if that fails
 */
export function useShowcase(name: string): { state: ShowcaseState; reload: () => Promise<void> } {
  return useLoad((signal) => fetchShowcase(name, signal), [name, i18n.language]);
}
