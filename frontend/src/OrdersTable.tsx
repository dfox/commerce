import { useEffect, useState, type FormEvent } from "react";
import { useTranslation } from "react-i18next";
import { ActionButton } from "./ActionButton";
import { httpError, responseError } from "./apiError";
import i18n, { apiFetch } from "./i18n";
import { formatMoney, type Money } from "./money";

// Matches Order.kt and OrderReturn.kt on the server
type OrderLine = {
  productId: string;
  name: string;
  quantity: number;
  unitPrice: Money;
  // How many can still be returned
  returnable: number;
};

type ReturnStatus = "STARTED" | "RESTOCKED" | "REFUNDED" | "REFUND_FAILED";

type OrderReturn = {
  id: string;
  startedAt: string;
  status: ReturnStatus;
  lines: { productId: string; quantity: number }[];
  amount: Money;
};

type Order = {
  id: string;
  placedAt: string;
  lines: OrderLine[];
  total: Money;
  returns: OrderReturn[];
};

type OrdersState =
  | { status: "loading" }
  | { status: "error"; message: string }
  | { status: "loaded"; orders: Order[] };

const RETURN_REFRESH_MS = 1000;

async function fetchOrders(signal: AbortSignal): Promise<Order[]> {
  const response = await apiFetch("/admin/orders", { signal });
  if (!response.ok) {
    throw httpError(i18n.t("errors.loadOrders"), response);
  }
  return response.json();
}

async function startReturn(orderId: string, lines: { productId: string; quantity: number }[]): Promise<void> {
  const response = await apiFetch(`/admin/orders/${orderId}/returns`, {
    method: "POST",
    headers: { "Content-Type": "application/json" },
    body: JSON.stringify({ lines }),
  });
  if (!response.ok) {
    throw await responseError(response, i18n.t("errors.startReturn"));
  }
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
  const [returningId, setReturningId] = useState<string | null>(null);
  const [reloads, setReloads] = useState(0);
  const [updating, setUpdating] = useState(false);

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
  }, [version, reloads, i18n.language]);

  // A return is finished by the other contexts after the request, so the orders reload until
  // every return has got to the end
  const unfinished =
    state.status === "loaded" &&
    state.orders.some((order) =>
      order.returns.some((orderReturn) => orderReturn.status === "STARTED" || orderReturn.status === "RESTOCKED"),
    );
  useEffect(() => {
    if (!unfinished) {
      return;
    }
    const timer = setTimeout(() => setReloads((count) => count + 1), RETURN_REFRESH_MS);
    return () => clearTimeout(timer);
  }, [unfinished, reloads]);

  // The form and its focused button go away, so focus goes back to the button that opened it
  function closeReturn(orderId: string) {
    setReturningId(null);
    requestAnimationFrame(() => document.getElementById(`return-${orderId}`)?.focus());
  }

  // Reloads whether or not the return was accepted, as after any other action
  async function submitReturn(orderId: string, lines: { productId: string; quantity: number }[]) {
    setUpdating(true);
    try {
      await startReturn(orderId, lines);
      closeReturn(orderId);
    } catch (error) {
      onError((error as Error).message);
    } finally {
      setUpdating(false);
      setReloads((count) => count + 1);
    }
  }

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
            <th scope="col"><span className="visually-hidden">{t("products.actions")}</span></th>
          </tr>
        </thead>
        <tbody>
          {state.orders.map((order) => (
            <OrderRows
              key={order.id}
              order={order}
              returning={returningId === order.id}
              disabled={updating}
              onOpenReturn={() => setReturningId(order.id)}
              onCancelReturn={() => closeReturn(order.id)}
              onSubmitReturn={(lines) => void submitReturn(order.id, lines)}
              onError={onError}
            />
          ))}
        </tbody>
      </table>
    </div>
  );
}

function OrderRows({
  order,
  returning,
  disabled,
  onOpenReturn,
  onCancelReturn,
  onSubmitReturn,
  onError,
}: {
  order: Order;
  returning: boolean;
  disabled: boolean;
  onOpenReturn: () => void;
  onCancelReturn: () => void;
  onSubmitReturn: (lines: { productId: string; quantity: number }[]) => void;
  onError: (message: string) => void;
}) {
  const { t } = useTranslation();
  const nothingReturnable = order.lines.every((line) => line.returnable === 0);

  return (
    <>
      <tr className={order.returns.length > 0 ? "has-returns" : undefined}>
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
        <td className="number">
          <ActionButton
            id={`return-${order.id}`}
            disabled={disabled || returning || nothingReturnable}
            aria-label={t("admin.returnItemsFrom", { order: order.id.slice(0, 8) })}
            onClick={onOpenReturn}
          >
            {t("admin.returnItems")}
          </ActionButton>
        </td>
      </tr>
      {order.returns.length > 0 && (
        <tr className="order-returns-row">
          <td colSpan={5}>
            <ReturnsTable order={order} />
          </td>
        </tr>
      )}
      {returning && (
        <tr>
          <td colSpan={5}>
            <ReturnForm
              order={order}
              disabled={disabled}
              onCancel={onCancelReturn}
              onSubmit={onSubmitReturn}
              onError={onError}
            />
          </td>
        </tr>
      )}
    </>
  );
}

// A symbol as well as the text, so the status isn't told by colour alone
const STATUS_SYMBOLS: Record<ReturnStatus, string> = {
  STARTED: "○",
  RESTOCKED: "◐",
  REFUNDED: "●",
  REFUND_FAILED: "▲",
};

function ReturnsTable({ order }: { order: Order }) {
  const { t } = useTranslation();

  return (
    <table className="returns-table">
      <caption>{t("admin.returnsFor", { order: order.id.slice(0, 8) })}</caption>
      <thead>
        <tr>
          <th scope="col">{t("admin.startedAt")}</th>
          <th scope="col">{t("admin.items")}</th>
          <th scope="col" className="number">{t("admin.amount")}</th>
          <th scope="col">{t("admin.status")}</th>
        </tr>
      </thead>
      <tbody>
        {order.returns.map((orderReturn) => (
          <tr key={orderReturn.id}>
            <td>{new Date(orderReturn.startedAt).toLocaleString(i18n.language)}</td>
            <td>
              {orderReturn.lines.map((line) => (
                <div key={line.productId}>
                  {t("admin.returnLine", {
                    quantity: line.quantity,
                    name: order.lines.find(({ productId }) => productId === line.productId)?.name,
                  })}
                </div>
              ))}
            </td>
            <td className="number">{formatMoney(orderReturn.amount)}</td>
            <td>
              <span className={`return-status return-status-${orderReturn.status.toLowerCase()}`}>
                <span aria-hidden="true">{STATUS_SYMBOLS[orderReturn.status]}</span>{" "}
                {t(`admin.returnStatus.${orderReturn.status}`)}
              </span>
            </td>
          </tr>
        ))}
      </tbody>
    </table>
  );
}

function ReturnForm({
  order,
  disabled,
  onCancel,
  onSubmit,
  onError,
}: {
  order: Order;
  disabled: boolean;
  onCancel: () => void;
  onSubmit: (lines: { productId: string; quantity: number }[]) => void;
  onError: (message: string) => void;
}) {
  const { t } = useTranslation();
  const returnable = order.lines.filter((line) => line.returnable > 0);
  const [quantities, setQuantities] = useState<Record<string, string>>({});

  // Typed quantities are checked here only so they can be sent as numbers. The server decides
  // whether they can come back.
  function submit(event: FormEvent) {
    event.preventDefault();
    if (disabled) {
      return;
    }
    const lines = [];
    for (const line of returnable) {
      const typed = quantities[line.productId] ?? "";
      const quantity = typed === "" ? 0 : Number(typed);
      if (!Number.isInteger(quantity)) {
        onError(i18n.t("errors.invalidQuantity", { quantity: typed }));
        return;
      }
      if (quantity !== 0) {
        lines.push({ productId: line.productId, quantity });
      }
    }
    onSubmit(lines);
  }

  return (
    <form
      className="admin-form return-form"
      onSubmit={submit}
      aria-label={t("admin.returnFrom", { order: order.id.slice(0, 8) })}
    >
      {returnable.map((line, index) => (
        <label key={line.productId}>
          {t("admin.returnQuantity", { name: line.name, count: line.returnable })}
          <input
            type="number"
            min={0}
            max={line.returnable}
            step={1}
            // The form replaces the button that opened it, so focus moves into it
            autoFocus={index === 0}
            value={quantities[line.productId] ?? ""}
            onChange={(event) =>
              setQuantities((current) => ({ ...current, [line.productId]: event.target.value }))
            }
          />
        </label>
      ))}
      <div className="admin-actions">
        <button type="submit" aria-disabled={disabled}>
          {t("admin.startReturn")}
        </button>
        <ActionButton disabled={disabled} onClick={onCancel}>
          {t("admin.cancelReturn")}
        </ActionButton>
      </div>
    </form>
  );
}
