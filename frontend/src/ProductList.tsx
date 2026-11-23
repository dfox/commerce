import { useRef } from "react";
import { useTranslation } from "react-i18next";
import { ActionButton } from "./ActionButton";
import { httpError } from "./apiError";
import { FacetPanel } from "./FacetPanel";
import { pickedKey, pickParams, type Picked } from "./facets";
import i18n, { apiFetch } from "./i18n";
import { formatMoney } from "./money";
import { pagePath, type Page } from "./paging";
import { Pager } from "./Pager";
import { PickedValues } from "./PickedValues";
import { productPath, type Product } from "./products";
import { useCollapsed } from "./useCollapsed";
import { useFacets } from "./useFacets";
import { usePages, type Pages } from "./usePages";

const FACETS_COLLAPSED_KEY = "facetsCollapsed";

async function fetchProducts(
  after: string | null,
  query: string,
  picked: Picked,
  signal?: AbortSignal,
): Promise<Page<Product>> {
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
): Pages<Product> {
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
  list: Pages<Product>;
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
                    key={product.id}
                    product={product}
                    inCart={cartQuantities.get(product.id) ?? 0}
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

/** One product in the grid, whose photo and name open its page, with its price, what's left and a button that adds it */
function ProductCard({
  product,
  inCart,
  canAdd,
  justAdded,
  onAdd,
}: {
  product: Product;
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
        <p className="m-0 whitespace-nowrap">{formatMoney(product.price)}</p>
      </div>
      <p className="m-0 text-sm text-muted">
        {product.available === 0 ? t("products.outOfStock") : t("products.inStock", { count: product.available })}
        {inCart > 0 && ` · ${t("products.countInCart", { count: inCart })}`}
      </p>
      <div className="mt-auto">
        {product.available === 0 ? (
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
