import { ACTIONS, NUMBER, TABLE, TD, TH } from "../ui/ui";
import { useTranslation } from "react-i18next";
import { ActionButton } from "../ui/ActionButton";
import { formatMoney } from "../money";
import { ShowMore } from "../ui/ShowMore";
import { usePagedList } from "../usePagedList";
import { fetchSales, fetchSummary, rebuildSales } from "./reportingApi";
import i18n from "../i18n";
import { useAction } from "../useAction";
import { useLoad } from "../useLoad";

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
  const summary = useLoad(fetchSummary, [version, i18n.language], onError);
  // Reloads whether or not the rebuild worked, as after any other action
  const rebuild = useAction(onError, async () => {
    await Promise.all([summary.reload(), list.reload()]);
  });

  return (
    <>
      <div className={ACTIONS}>
        <ActionButton variant="small" disabled={rebuild.running || state.status === "loading"} onClick={() => void rebuild.run(rebuildSales)}>
          {t("admin.rebuildSales")}
        </ActionButton>
        {summary.state.status === "loaded" && (
          <p role="status">{t("admin.countedFrom", { count: summary.state.value.orders })}</p>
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
