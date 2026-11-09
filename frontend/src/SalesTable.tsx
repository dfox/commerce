import { useEffect, useState } from "react";
import { useTranslation } from "react-i18next";
import { ActionButton } from "./ActionButton";
import { httpError } from "./apiError";
import i18n, { apiFetch } from "./i18n";
import { formatMoney, type Money } from "./money";

// Matches Sales.kt and ProductSales.kt on the server
type Sales = {
  orders: number;
  products: { productId: string; sku: string; name: string; unitsSold: number; revenue: Money }[];
};

type SalesState =
  | { status: "loading" }
  | { status: "error"; message: string }
  | { status: "loaded"; sales: Sales };

async function fetchSales(signal?: AbortSignal): Promise<Sales> {
  const response = await apiFetch("/admin/sales", { signal });
  if (!response.ok) {
    throw httpError(i18n.t("errors.loadSales"), response);
  }
  return response.json();
}

async function rebuildSales(): Promise<void> {
  const response = await apiFetch("/admin/sales/rebuild", { method: "POST" });
  if (!response.ok) {
    throw httpError(i18n.t("errors.rebuildSales"), response);
  }
}

// The sales are a read model kept up to date from order events, so they can be a moment behind
// a new order. Changing the version reloads them, because a new order may have been placed.
export function SalesTable({
  version,
  onError,
}: {
  version: number;
  onError: (message: string) => void;
}) {
  const { t } = useTranslation();
  const [state, setState] = useState<SalesState>({ status: "loading" });
  const [rebuilding, setRebuilding] = useState(false);

  useEffect(() => {
    const controller = new AbortController();

    fetchSales(controller.signal)
      .then((sales) => setState({ status: "loaded", sales }))
      .catch((error: Error) => {
        if (!controller.signal.aborted) {
          setState({ status: "error", message: error.message });
          onError(error.message);
        }
      });

    return () => controller.abort();
  }, [version, i18n.language]);

  // Reloads whether or not the rebuild worked, as after any other action
  async function rebuild() {
    setRebuilding(true);
    try {
      await rebuildSales();
    } catch (error) {
      onError((error as Error).message);
    }
    try {
      setState({ status: "loaded", sales: await fetchSales() });
    } catch (error) {
      onError((error as Error).message);
    } finally {
      setRebuilding(false);
    }
  }

  return (
    <>
      <div className="admin-actions">
        <ActionButton disabled={rebuilding || state.status === "loading"} onClick={() => void rebuild()}>
          {t("admin.rebuildSales")}
        </ActionButton>
        {state.status === "loaded" && (
          <p role="status">{t("admin.countedFrom", { count: state.sales.orders })}</p>
        )}
      </div>
      {state.status === "loading" && <p>{t("loading")}</p>}
      {state.status === "error" && <p>{state.message}</p>}
      {state.status === "loaded" && state.sales.products.length === 0 && <p>{t("admin.noSales")}</p>}
      {state.status === "loaded" && state.sales.products.length > 0 && (
        <div className="scrollable">
          <table>
            <thead>
              <tr>
                <th scope="col">{t("products.sku")}</th>
                <th scope="col">{t("products.name")}</th>
                <th scope="col" className="number">{t("admin.unitsSold")}</th>
                <th scope="col" className="number">{t("admin.revenue")}</th>
              </tr>
            </thead>
            <tbody>
              {state.sales.products.map((product) => (
                <tr key={product.productId}>
                  <td>{product.sku}</td>
                  <td>{product.name}</td>
                  <td className="number">{product.unitsSold}</td>
                  <td className="number">{formatMoney(product.revenue)}</td>
                </tr>
              ))}
            </tbody>
          </table>
        </div>
      )}
    </>
  );
}
