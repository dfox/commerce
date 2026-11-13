import { useRef } from "react";
import { useTranslation } from "react-i18next";
import { ActionButton } from "./ActionButton";
import { httpError } from "./apiError";
import i18n, { apiFetch } from "./i18n";
import { formatMoney, type Money } from "./money";
import { pagePath, type Page } from "./paging";
import { Pager } from "./Pager";
import { SearchBox } from "./SearchBox";
import { usePages, type Pages } from "./usePages";

type Product = {
  id: string;
  sku: string;
  name: string;
  description: string;
  price: Money;
  available: number;
};

async function fetchProducts(after: string | null, query: string, signal?: AbortSignal): Promise<Page<Product>> {
  const response = await apiFetch(pagePath("/products", after, query), { signal });
  if (!response.ok) {
    throw httpError(i18n.t("errors.loadProducts"), response);
  }
  return response.json();
}

// Changing the version reloads the products, because their availability may have changed
export function useProducts(
  version: number,
  query: string,
  onError: (message: string) => void,
): Pages<Product> {
  return usePages((after, signal) => fetchProducts(after, query, signal), version, onError, query);
}

export function ProductList({
  list,
  query,
  onSearch,
  cartQuantities,
  canAdd,
  onAdd,
}: {
  list: Pages<Product>;
  // What the list was searched for, which is blank for every product
  query: string;
  onSearch: (query: string) => void;
  // How many of each product the cart holds. Adding to a cart doesn't reserve stock, so this is
  // shown beside what's available rather than subtracted from it.
  cartQuantities: Map<string, number>;
  canAdd: boolean;
  onAdd: (productId: string) => void;
}) {
  const { t } = useTranslation();
  const { state } = list;
  const tableRef = useRef<HTMLTableElement>(null);

  return (
    <section>
      <h2>{t("products.title")}</h2>
      <SearchBox onSearch={onSearch} />
      {state.status === "loading" && <p>{t("loading")}</p>}
      {state.status === "error" && <p>{state.message}</p>}
      {state.status === "loaded" && state.items.length === 0 && <NoProducts query={query} />}
      {state.status === "loaded" && state.items.length > 0 && (
        <div className="scrollable">
          <table ref={tableRef}>
            <thead>
              <tr>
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
          <Pager pages={list} label={t("paging.productPages")} top={tableRef} />
        </div>
      )}
    </section>
  );
}

/** Why the list is empty, which is announced, since it can follow a search typed a moment ago */
export function NoProducts({ query }: { query: string }) {
  const { t } = useTranslation();

  return (
    <p role="status">
      {query.trim() === "" ? t("products.empty") : t("products.noMatches", { query: query.trim() })}
    </p>
  );
}
