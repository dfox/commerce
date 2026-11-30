import { useEffect, useState } from "react";
import { ACTIONS, NUMBER, TABLE, TD, TH } from "../ui/ui";
import { useTranslation } from "react-i18next";
import { ActionButton } from "../ui/ActionButton";
import { httpError } from "../apiError";
import i18n, { apiFetch } from "../i18n";
import { formatMoney, type Money } from "../money";
import { pagePath, type Page } from "../paging";
import { ShowMore } from "../ui/ShowMore";
import { usePagedList } from "../usePagedList";

// Matches ProductSales.kt on the server
type ProductSales = { productId: string; sku: string; name: string; unitsSold: number; revenue: Money };

// Matches SalesSummary.kt on the server
type SalesSummary = { orders: number; revenue: Money };

type SummaryState =
  | { status: "loading" }
  | { status: "error"; message: string }
  | { status: "loaded"; summary: SalesSummary };

async function fetchSales(after: string | null, signal?: AbortSignal): Promise<Page<ProductSales>> {
  const response = await apiFetch(pagePath("/admin/sales", after), { signal });
  if (!response.ok) {
    throw httpError(i18n.t("errors.loadSales"), response);
  }
  return response.json();
}

async function fetchSummary(signal?: AbortSignal): Promise<SalesSummary> {
  const response = await apiFetch("/admin/sales/summary", { signal });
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
  const list = usePagedList(fetchSales, version, onError);
  const { state } = list;
  const [summary, setSummary] = useState<SummaryState>({ status: "loading" });
  const [rebuilding, setRebuilding] = useState(false);

  useEffect(() => {
    const controller = new AbortController();

    fetchSummary(controller.signal)
      .then((summary) => setSummary({ status: "loaded", summary }))
      .catch((error: Error) => {
        if (!controller.signal.aborted) {
          setSummary({ status: "error", message: error.message });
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
      setSummary({ status: "loaded", summary: await fetchSummary() });
    } catch (error) {
      onError((error as Error).message);
    }
    try {
      await list.reload();
    } catch (error) {
      onError((error as Error).message);
    } finally {
      setRebuilding(false);
    }
  }

  return (
    <>
      <div className={ACTIONS}>
        <ActionButton variant="small" disabled={rebuilding || state.status === "loading"} onClick={() => void rebuild()}>
          {t("admin.rebuildSales")}
        </ActionButton>
        {summary.status === "loaded" && (
          <p role="status">{t("admin.countedFrom", { count: summary.summary.orders })}</p>
        )}
      </div>
      {state.status === "loading" && <p>{t("loading")}</p>}
      {state.status === "error" && <p>{state.message}</p>}
      {state.status === "loaded" && state.items.length === 0 && <p>{t("admin.noSales")}</p>}
      {state.status === "loaded" && state.items.length > 0 && (
        <div className="overflow-x-auto">
          <table className={TABLE}>
            <thead>
              <tr>
                <th scope="col" className={TH}>{t("products.sku")}</th>
                <th scope="col" className={TH}>{t("products.name")}</th>
                <th scope="col" className={`${TH} ${NUMBER}`}>{t("admin.unitsSold")}</th>
                <th scope="col" className={`${TH} ${NUMBER}`}>{t("admin.revenue")}</th>
              </tr>
            </thead>
            <tbody>
              {state.items.map((product) => (
                <tr key={product.productId}>
                  <td className={TD}>{product.sku}</td>
                  <td className={TD}>{product.name}</td>
                  <td className={`${TD} ${NUMBER}`}>{product.unitsSold}</td>
                  <td className={`${TD} ${NUMBER}`}>{formatMoney(product.revenue)}</td>
                </tr>
              ))}
            </tbody>
          </table>
        </div>
      )}
      <ShowMore list={list} label={t("paging.showMoreSales")} />
    </>
  );
}
