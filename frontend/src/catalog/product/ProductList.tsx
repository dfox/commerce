import { useRef } from "react";
import { useTranslation } from "react-i18next";
import { ActionButton, buttonClass } from "../../ui/ActionButton";
import { httpError } from "../../apiError";
import { FacetPanel } from "../search/FacetPanel";
import { pickedKey, pickParams } from "../search/facets";
import i18n, { apiFetch } from "../../i18n";
import { formatMoney } from "../../money";
import { pagePath } from "../../paging";
import { Pager } from "../../ui/Pager";
import { PickedValues } from "../search/PickedValues";
import { productPath } from "./product";
import { useCollapsed } from "../../ui/useCollapsed";
import { useFacets } from "../search/useFacets";
import { usePages, type Pages } from "../../usePages";
import type { Picked } from "../search/types";
import type { Page } from "../../types";
import type { Listing } from "./types";

const FACETS_COLLAPSED_KEY = "facetsCollapsed";

async function fetchProducts(
  after: string | null,
  query: string,
  picked: Picked,
  signal?: AbortSignal,
): Promise<Page<Listing>> {
  const response = await apiFetch(pagePath("/products", after, query, pickParams(picked)), { signal });
  if (!response.ok) {
    throw httpError(i18n.t("errors.loadProducts"), response);
  }
  return response.json();
}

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
        {facets.status === "loaded" && facets.facets.length > 0 && (
          <ActionButton variant="small" aria-expanded={!facetsCollapsed} onClick={() => setFacetsCollapsed(!facetsCollapsed)}>
            {facetsCollapsed ? t("facets.show") : t("facets.hide")}
          </ActionButton>
        )}
        <PickedValues facets={facets.status === "loaded" ? facets.facets : []} picked={picked} onChange={onPick} />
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

/**
 * One listing in the grid, whose photo and name open its page, with its price and what's left. A
 * product has a button that adds it, but a family has a link, since which of its products to add
 * is chosen on the page.
 */
function ProductCard({
  product,
  inCart,
  canAdd,
  justAdded,
  onAdd,
}: {
  product: Listing;
  inCart: number;
  canAdd: boolean;
  justAdded: boolean;
  onAdd: (productId: string) => void;
}) {
  const { t } = useTranslation();

  return (
    <li className="flex flex-col gap-3">
      {/* The name's link says where it goes, so this one is left out of the tab order and reading order */}
      <a href={productPath(product.id)} tabIndex={-1} aria-hidden="true" className="block overflow-hidden bg-surface">
        {product.photos.length > 0 ? (
          <img
            className="block aspect-square w-full object-cover transition-transform duration-500 hover:scale-105"
            src={product.photos[0].url}
            alt=""
            loading="lazy"
          />
        ) : (
          <span className="block aspect-square w-full" />
        )}
      </a>
      <div className="flex items-baseline justify-between gap-4">
        <h3 className="m-0 text-base font-medium">
          <a href={productPath(product.id)} className="text-ink no-underline hover:text-accent">{product.name}</a>
        </h3>
        <p className="m-0 whitespace-nowrap">
          {product.family?.pricesDiffer ? t("products.priceFrom", { price: formatMoney(product.price) }) : formatMoney(product.price)}
        </p>
      </div>
      {product.family !== null && (
        <p className="m-0 text-sm text-muted">
          {product.family.options.map(({ name, count }) => t("products.optionCount", { name, values: count })).join(" · ")}
        </p>
      )}
      <p className="m-0 text-sm text-muted">
        {product.available === 0 ? t("products.outOfStock") : t("products.inStock", { count: product.available })}
        {inCart > 0 && ` · ${t("products.countInCart", { count: inCart })}`}
      </p>
      <div className="mt-auto">
        {product.family !== null ? (
          <a
            href={productPath(product.id)}
            className={`${buttonClass("secondary")} no-underline`}
            aria-label={t("products.chooseOptionsOf", { name: product.name })}
          >
            {t("products.chooseOptions")}
          </a>
        ) : product.available === 0 ? (
          <ActionButton variant="secondary" disabled aria-label={t("products.itemOutOfStock", { name: product.name })}>
            {t("products.outOfStock")}
          </ActionButton>
        ) : (
          <ActionButton
            variant="secondary"
            // The server would reject more than is available, and it still decides
            disabled={!canAdd || inCart >= product.available}
            aria-label={addLabel(product.name, justAdded)}
            onClick={() => onAdd(product.id)}
          >
            {justAdded ? t("products.added") : t("products.addToCart")}
          </ActionButton>
        )}
      </div>
    </li>
  );
}

/** An add button's name, which says what it did for a moment after it was pressed, as its text does */
export function addLabel(name: string, justAdded: boolean): string {
  return justAdded ? i18n.t("products.addedItem", { name }) : i18n.t("products.addItemToCart", { name });
}

/**
 * Why the list is empty, which is announced, since it can follow a search typed a moment ago. A
 * `filtered` list can be empty because of what's picked rather than what's typed.
 */
export function NoProducts({ query, filtered = false }: { query: string; filtered?: boolean }) {
  const { t } = useTranslation();

  return (
    <p role="status">
      {filtered
        ? t("products.noFilteredMatches")
        : query.trim() === ""
          ? t("products.empty")
          : t("products.noMatches", { query: query.trim() })}
    </p>
  );
}
