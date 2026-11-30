import { useRef } from "react";
import { useTranslation } from "react-i18next";
import { ActionButton } from "../../ui/ActionButton";
import { FacetPanel } from "../search/FacetPanel";
import { Pager } from "../../ui/Pager";
import { PickedValues } from "../search/PickedValues";
import { useCollapsed } from "../../ui/useCollapsed";
import { useFacets } from "../search/useFacets";
import { type Pages } from "../../usePages";
import type { Picked } from "../search/types";
import type { Listing } from "./types";
import { ProductCard } from "./ProductCard";
import { NoProducts } from "./NoProducts";

const FACETS_COLLAPSED_KEY = "facetsCollapsed";

export function ProductList({
  list,
  query,
  picked,
  onPick,
  onError,
  cartQuantities,
  canAdd,
  recentlyAdded,
  onAdd,
}: {
  list: Pages<Listing>;
  // What the list was searched for, which is blank for every product
  query: string;
  // The attribute values that narrow the list
  picked: Picked;
  onPick: (picked: Picked) => void;
  onError: (message: string) => void;
  // How many of each product the cart holds. Adding to a cart doesn't reserve stock, so this is
  // shown beside what's available rather than subtracted from it.
  cartQuantities: Map<string, number>;
  canAdd: boolean;
  // The product added a moment ago, whose button says so
  recentlyAdded: string | null;
  onAdd: (productId: string) => void;
}) {
  const { t } = useTranslation();
  const { state } = list;
  const gridRef = useRef<HTMLUListElement>(null);
  const facets = useFacets(query, picked, onError);
  const [facetsCollapsed, setFacetsCollapsed] = useCollapsed(FACETS_COLLAPSED_KEY);

  return (
    // A container, so the grid and the facets beside it fit the width they have rather than the window's
    <section className="@container">
      <h2 className="mb-6 text-xs font-medium uppercase tracking-widest text-muted">
        {query.trim() === "" ? t("products.title") : t("products.resultsFor", { query: query.trim() })}
      </h2>
      <div className="flex flex-wrap items-center gap-x-4 gap-y-2 has-[>:not(:empty)]:mb-4">
        {facets.status === "loaded" && facets.value.length > 0 && (
          <ActionButton variant="small" aria-expanded={!facetsCollapsed} onClick={() => setFacetsCollapsed(!facetsCollapsed)}>
            {facetsCollapsed ? t("facets.show") : t("facets.hide")}
          </ActionButton>
        )}
        <PickedValues facets={facets.status === "loaded" ? facets.value : []} picked={picked} onChange={onPick} />
      </div>
      <div className="flex flex-col gap-x-8 gap-y-3 @3xl:flex-row">
        <FacetPanel state={facets} hidden={facetsCollapsed} picked={picked} onChange={onPick} />
        <div className="min-w-0 flex-1">
          {state.status === "loading" && <p>{t("loading")}</p>}
          {state.status === "error" && <p>{state.message}</p>}
          {state.status === "loaded" && state.items.length === 0 && <NoProducts query={query} filtered={picked.length > 0} />}
          {state.status === "loaded" && state.items.length > 0 && (
            <>
              <ul ref={gridRef} className="m-0 grid list-none grid-cols-2 gap-x-6 gap-y-12 p-0 @3xl:grid-cols-3 @6xl:grid-cols-4">
                {state.items.map((product) => (
                  <ProductCard
                    key={product.family?.id ?? product.id}
                    product={product}
                    inCart={countInCart(product, cartQuantities)}
                    canAdd={canAdd}
                    justAdded={recentlyAdded === product.id}
                    onAdd={onAdd}
                  />
                ))}
              </ul>
              <Pager pages={list} label={t("paging.productPages")} top={gridRef} />
            </>
          )}
        </div>
      </div>
    </section>
  );
}

/** How many the cart holds of the listing's product, or of all its family's */
function countInCart({ id, family }: Listing, cartQuantities: Map<string, number>): number {
  return (family?.products ?? [id]).reduce((count, productId) => count + (cartQuantities.get(productId) ?? 0), 0);
}
