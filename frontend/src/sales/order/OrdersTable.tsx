import { useEffect, useState, type FormEvent } from "react";
import { ACTIONS, HEADING, INPUT, LABEL, NUMBER, TABLE, TD, TH } from "../../ui/ui";
import { useTranslation } from "react-i18next";
import { ActionButton, buttonClass } from "../../ui/ActionButton";
import { httpError, responseError } from "../../apiError";
import { EntityLink } from "../../events/EntityLink";
import i18n, { apiFetch } from "../../i18n";
import { formatMoney, type Money } from "../../money";
import { pagePath, type Page } from "../../paging";
import type { Photo } from "../../catalog/photo/photo";
import { ProductPhoto } from "../../catalog/photo/ProductPhoto";
import { ShowMore } from "../../ui/ShowMore";
import { usePagedList } from "../../usePagedList";

// Matches Order.kt and OrderReturn.kt on the server
type OrderLine = {
  productId: string;
  name: string;
  quantity: number;
  unitPrice: Money;
  // How many can still be returned
  returnable: number;
  // The product's main photo when the order was placed
  photo: Photo | null;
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

const RETURN_REFRESH_MS = 1000;

async function fetchOrders(after: string | null, signal?: AbortSignal): Promise<Page<Order>> {
  const response = await apiFetch(pagePath("/admin/orders", after), { signal });
  if (!response.ok) {
    throw httpError(i18n.t("errors.loadOrders"), response);
  }
  return response.json();
}

async function startReturn(
  orderId: string,
  requestId: string,
  lines: { productId: string; quantity: number }[],
): Promise<void> {
  const response = await apiFetch(`/admin/orders/${orderId}/returns`, {
    method: "POST",
    headers: { "Content-Type": "application/json" },
    body: JSON.stringify({ requestId, lines }),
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
  const list = usePagedList(fetchOrders, version, onError);
  const { state } = list;
  const [returningId, setReturningId] = useState<string | null>(null);
  // Made when the form opens and sent with every try from it, so a retry after a lost response
  // is recognised rather than starting a second return
  const [requestId, setRequestId] = useState("");
  const [updating, setUpdating] = useState(false);

  function reload() {
    list.reload().catch((error: Error) => onError(error.message));
  }

  // A return is finished by the other contexts after the request, so the orders reload until
  // every return has got to the end
  const unfinished =
    state.status === "loaded" &&
    state.items.some((order) =>
      order.returns.some((orderReturn) => orderReturn.status === "STARTED" || orderReturn.status === "RESTOCKED"),
    );
  useEffect(() => {
    if (!unfinished) {
      return;
    }
    const timer = setTimeout(reload, RETURN_REFRESH_MS);
    return () => clearTimeout(timer);
  }, [unfinished, state]);

  // The form and its focused button go away, so focus goes back to the button that opened it
  function closeReturn(orderId: string) {
    setReturningId(null);
    requestAnimationFrame(() => document.getElementById(`return-${orderId}`)?.focus());
  }

  // Reloads whether or not the return was accepted, as after any other action
  async function submitReturn(orderId: string, lines: { productId: string; quantity: number }[]) {
    setUpdating(true);
    try {
      await startReturn(orderId, requestId, lines);
      closeReturn(orderId);
    } catch (error) {
      onError((error as Error).message);
    } finally {
      setUpdating(false);
      reload();
    }
  }

  if (state.status === "loading") {
    return <p>{t("loading")}</p>;
  }
  if (state.status === "error") {
    return <p>{state.message}</p>;
  }
  if (state.items.length === 0) {
    return <p>{t("admin.noOrders")}</p>;
  }

  return (
    <>
      <div className="overflow-x-auto">
        <table className={TABLE}>
          <thead>
            <tr>
              <th scope="col" className={TH}>{t("admin.placedAt")}</th>
              <th scope="col" className={TH}>{t("admin.order")}</th>
              <th scope="col" className={TH}>{t("admin.items")}</th>
              <th scope="col" className={`${TH} ${NUMBER}`}>{t("admin.total")}</th>
              <th scope="col" className={TH}><span className="sr-only">{t("products.actions")}</span></th>
            </tr>
          </thead>
          <tbody>
            {state.items.map((order) => (
              <OrderRows
                key={order.id}
                order={order}
                returning={returningId === order.id}
                disabled={updating}
                onOpenReturn={() => {
                  setReturningId(order.id);
                  setRequestId(crypto.randomUUID());
                }}
                onCancelReturn={() => closeReturn(order.id)}
                onSubmitReturn={(lines) => void submitReturn(order.id, lines)}
                onError={onError}
              />
            ))}
          </tbody>
        </table>
      </div>
      <ShowMore list={list} label={t("paging.showMoreOrders")} />
    </>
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
      <tr>
        <td className={TD}>{new Date(order.placedAt).toLocaleString(i18n.language)}</td>
        <td className={TD}><EntityLink target={{ kind: "orders", id: order.id }} /></td>
        <td className={TD}>
          {order.lines.map((line) => (
            <div key={line.productId} className="flex items-center gap-2 py-0.5">
              <ProductPhoto photo={line.photo} small />
              {t("admin.orderLine", {
                quantity: line.quantity,
                name: line.name,
                price: formatMoney(line.unitPrice),
              })}
            </div>
          ))}
        </td>
        <td className={`${TD} ${NUMBER}`}>{formatMoney(order.total)}</td>
        <td className={`${TD} ${NUMBER}`}>
          <ActionButton
            variant="small"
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
        <tr>
          <td colSpan={5} className={`${TD} bg-surface`}>
            <ReturnsTable order={order} />
          </td>
        </tr>
      )}
      {returning && (
        <tr>
          <td colSpan={5} className={`${TD} bg-surface`}>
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

// A refund that failed needs someone to look at it, so it stands out
const STATUS_COLOURS: Record<ReturnStatus, string> = {
  STARTED: "border-line text-muted",
  RESTOCKED: "border-line text-ink",
  REFUNDED: "border-success text-success",
  REFUND_FAILED: "border-danger text-danger",
};

function ReturnsTable({ order }: { order: Order }) {
  const { t } = useTranslation();

  return (
    <table className={TABLE}>
      <caption className={`${HEADING} pb-2 text-left`}>{t("admin.returnsFor", { order: order.id.slice(0, 8) })}</caption>
      <thead>
        <tr>
          <th scope="col" className={TH}>{t("admin.startedAt")}</th>
          <th scope="col" className={TH}>{t("admin.items")}</th>
          <th scope="col" className={`${TH} ${NUMBER}`}>{t("admin.amount")}</th>
          <th scope="col" className={TH}>{t("admin.status")}</th>
        </tr>
      </thead>
      <tbody>
        {order.returns.map((orderReturn) => (
          <tr key={orderReturn.id}>
            <td className={TD}>{new Date(orderReturn.startedAt).toLocaleString(i18n.language)}</td>
            <td className={TD}>
              {orderReturn.lines.map((line) => (
                <div key={line.productId}>
                  {t("admin.returnLine", {
                    quantity: line.quantity,
                    name: order.lines.find(({ productId }) => productId === line.productId)?.name,
                  })}
                </div>
              ))}
            </td>
            <td className={`${TD} ${NUMBER}`}>{formatMoney(orderReturn.amount)}</td>
            <td className={TD}>
              <span className={`inline-flex items-center gap-1 border border-solid px-2 py-0.5 text-xs ${STATUS_COLOURS[orderReturn.status]}`}>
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
      className="flex flex-wrap items-end gap-4"
      onSubmit={submit}
      aria-label={t("admin.returnFrom", { order: order.id.slice(0, 8) })}
    >
      {returnable.map((line, index) => (
        <label key={line.productId} className={LABEL}>
          {t("admin.returnQuantity", { name: line.name, count: line.returnable })}
          <input
            className={`${INPUT} w-24`}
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
      <div className={ACTIONS}>
        <button type="submit" className={buttonClass("primary")} aria-disabled={disabled}>
          {t("admin.startReturn")}
        </button>
        <ActionButton variant="small" disabled={disabled} onClick={onCancel}>
          {t("admin.cancelReturn")}
        </ActionButton>
      </div>
    </form>
  );
}
