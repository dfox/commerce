import { useEffect, useState } from "react";
import { useTranslation } from "react-i18next";
import { httpError } from "./apiError";
import i18n, { apiFetch } from "./i18n";
import { formatMoney, type Money } from "./money";

type Order = {
  id: string;
  placedAt: string;
  lines: { productId: string; name: string; quantity: number; unitPrice: Money }[];
  total: Money;
};

type OrdersState =
  | { status: "loading" }
  | { status: "error"; message: string }
  | { status: "loaded"; orders: Order[] };

async function fetchOrders(signal: AbortSignal): Promise<Order[]> {
  const response = await apiFetch("/admin/orders", { signal });
  if (!response.ok) {
    throw httpError(i18n.t("errors.loadOrders"), response);
  }
  return response.json();
}

// Changing the version reloads the orders, because a new one may have been placed
export function OrdersTable({
  version,
  onError,
}: {
  version: number;
  onError: (message: string) => void;
}) {
  const { t } = useTranslation();
  const [state, setState] = useState<OrdersState>({ status: "loading" });

  useEffect(() => {
    const controller = new AbortController();

    fetchOrders(controller.signal)
      .then((orders) => setState({ status: "loaded", orders }))
      .catch((error: Error) => {
        if (!controller.signal.aborted) {
          setState({ status: "error", message: error.message });
          onError(error.message);
        }
      });

    return () => controller.abort();
  }, [version, i18n.language]);

  if (state.status === "loading") {
    return <p>{t("loading")}</p>;
  }
  if (state.status === "error") {
    return <p>{state.message}</p>;
  }
  if (state.orders.length === 0) {
    return <p>{t("admin.noOrders")}</p>;
  }

  return (
    <div className="scrollable">
      <table>
        <thead>
          <tr>
            <th scope="col">{t("admin.placedAt")}</th>
            <th scope="col">{t("admin.order")}</th>
            <th scope="col">{t("admin.items")}</th>
            <th scope="col" className="number">{t("admin.total")}</th>
          </tr>
        </thead>
        <tbody>
          {state.orders.map((order) => (
            <tr key={order.id}>
              <td>{new Date(order.placedAt).toLocaleString(i18n.language)}</td>
              <td><code title={order.id}>{order.id.slice(0, 8)}</code></td>
              <td>
                {order.lines.map((line) => (
                  <div key={line.productId}>
                    {t("admin.orderLine", {
                      quantity: line.quantity,
                      name: line.name,
                      price: formatMoney(line.unitPrice),
                    })}
                  </div>
                ))}
              </td>
              <td className="number">{formatMoney(order.total)}</td>
            </tr>
          ))}
        </tbody>
      </table>
    </div>
  );
}
