import { useEffect, useState } from "react";
import { useTranslation } from "react-i18next";
import { ActionButton } from "./ActionButton";
import { httpError } from "./apiError";
import i18n, { apiFetch } from "./i18n";
import { formatMoney, type Money } from "./money";

type Product = {
  id: string;
  sku: string;
  name: string;
  description: string;
  price: Money;
  available: number;
};

export type ProductsState =
  | { status: "loading" }
  | { status: "error"; message: string }
  | { status: "loaded"; products: Product[] };

async function fetchProducts(signal: AbortSignal): Promise<Product[]> {
  const response = await apiFetch("/products", { signal });
  if (!response.ok) {
    throw httpError(i18n.t("errors.loadProducts"), response);
  }
  return response.json();
}

// Changing the version reloads the products, because their availability may have changed
export function useProducts(version: number, onError: (message: string) => void): ProductsState {
  const [state, setState] = useState<ProductsState>({ status: "loading" });

  useEffect(() => {
    const controller = new AbortController();

    fetchProducts(controller.signal)
      .then((products) => setState({ status: "loaded", products }))
      .catch((error: Error) => {
        if (!controller.signal.aborted) {
          setState({ status: "error", message: error.message });
          onError(error.message);
        }
      });

    return () => controller.abort();
  }, [version, i18n.language]);

  return state;
}

export function ProductList({
  state,
  cartQuantities,
  canAdd,
  onAdd,
}: {
  state: ProductsState;
  // How many of each product the cart holds. Adding to a cart doesn't reserve stock, so this is
  // shown beside what's available rather than subtracted from it.
  cartQuantities: Map<string, number>;
  canAdd: boolean;
  onAdd: (productId: string) => void;
}) {
  const { t } = useTranslation();

  return (
    <section>
      <h2>{t("products.title")}</h2>
      {state.status === "loading" && <p>{t("loading")}</p>}
      {state.status === "error" && <p>{state.message}</p>}
      {state.status === "loaded" && state.products.length === 0 && (
        <p>{t("products.empty")}</p>
      )}
      {state.status === "loaded" && state.products.length > 0 && (
        <div className="scrollable">
          <table>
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
              {state.products.map((product) => (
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
        </div>
      )}
    </section>
  );
}
