import { useRef } from "react";
import { useTranslation } from "react-i18next";
import { ActionButton } from "./ActionButton";
import { httpError } from "./apiError";
import { FacetPanel } from "./FacetPanel";
import { pickedKey, pickParams, type Picked } from "./facets";
import i18n, { apiFetch } from "./i18n";
import { formatMoney, type Money } from "./money";
import { pagePath, type Page } from "./paging";
import { Pager } from "./Pager";
import type { Photo } from "./photo";
import { PickedValues } from "./PickedValues";
import { PhotoGallery } from "./PhotoGallery";
import { SearchBox } from "./SearchBox";
import { useCollapsed } from "./useCollapsed";
import { useFacets } from "./useFacets";
import { usePages, type Pages } from "./usePages";

const FACETS_COLLAPSED_KEY = "facetsCollapsed";

type Product = {
  id: string;
  sku: string;
  name: string;
  description: string;
  price: Money;
  available: number;
  photos: Photo[];
};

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
  onSearch,
  picked,
  onPick,
  onError,
  cartQuantities,
  canAdd,
  onAdd,
}: {
  list: Pages<Product>;
  // What the list was searched for, which is blank for every product
  query: string;
  onSearch: (query: string) => void;
  // The attribute values that narrow the list
  picked: Picked;
  onPick: (picked: Picked) => void;
  onError: (message: string) => void;
  // How many of each product the cart holds. Adding to a cart doesn't reserve stock, so this is
  // shown beside what's available rather than subtracted from it.
  cartQuantities: Map<string, number>;
  canAdd: boolean;
  onAdd: (productId: string) => void;
}) {
  const { t } = useTranslation();
  const { state } = list;
  const tableRef = useRef<HTMLTableElement>(null);
  const facets = useFacets(query, picked, onError);
  const [facetsCollapsed, setFacetsCollapsed] = useCollapsed(FACETS_COLLAPSED_KEY);

  return (
    <section className="products">
      <h2>{t("products.title")}</h2>
      <SearchBox onSearch={onSearch} />
      <div className="results-bar">
        {facets.status === "loaded" && facets.facets.length > 0 && (
          <ActionButton aria-expanded={!facetsCollapsed} onClick={() => setFacetsCollapsed(!facetsCollapsed)}>
            {facetsCollapsed ? t("facets.show") : t("facets.hide")}
          </ActionButton>
        )}
        <PickedValues facets={facets.status === "loaded" ? facets.facets : []} picked={picked} onChange={onPick} />
      </div>
      <div className="product-browser">
        <FacetPanel state={facets} hidden={facetsCollapsed} picked={picked} onChange={onPick} />
        <div className="product-results">
          {state.status === "loading" && <p>{t("loading")}</p>}
          {state.status === "error" && <p>{state.message}</p>}
          {state.status === "loaded" && state.items.length === 0 && <NoProducts query={query} filtered={picked.length > 0} />}
          {state.status === "loaded" && state.items.length > 0 && (
            <>
              <div className="scrollable">
                <table ref={tableRef}>
                  <thead>
                    <tr>
                      <th scope="col"><span className="visually-hidden">{t("products.photo")}</span></th>
                      <th scope="col">{t("products.sku")}</th>
                      <th scope="col">{t("products.name")}</th>
                      <th scope="col">{t("products.description")}</th>
                      <th scope="col" className="number">{t("products.price")}</th>
                      <th scope="col" className="number">{t("products.available")}</th>
                      <th scope="col" className="number">{t("products.inCart")}</th>
                      <th scope="col"><span className="visually-hidden">{t("products.actions")}</span></th>
                    </tr>
                  </thead>
                  <tbody>
                    {state.items.map((product) => (
                      <tr key={product.id}>
                        <td><PhotoGallery name={product.name} photos={product.photos} /></td>
                        <td>{product.sku}</td>
                        <td>{product.name}</td>
                        <td>{product.description}</td>
                        <td className="number">{formatMoney(product.price)}</td>
                        <td className="number">{product.available}</td>
                        <td className="number">{cartQuantities.get(product.id)}</td>
                        <td className="number">
                          {product.available === 0 ? (
                            <ActionButton disabled aria-label={t("products.itemOutOfStock", { name: product.name })}>
                              {t("products.outOfStock")}
                            </ActionButton>
                          ) : (
                            <ActionButton
                              // The server would reject more than is available, and it still decides
                              disabled={!canAdd || (cartQuantities.get(product.id) ?? 0) >= product.available}
                              aria-label={t("products.addItemToCart", { name: product.name })}
                              onClick={() => onAdd(product.id)}
                            >
                              {t("products.addToCart")}
                            </ActionButton>
                          )}
                        </td>
                      </tr>
                    ))}
                  </tbody>
                </table>
              </div>
              <Pager pages={list} label={t("paging.productPages")} top={tableRef} />
            </>
          )}
        </div>
      </div>
    </section>
  );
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
