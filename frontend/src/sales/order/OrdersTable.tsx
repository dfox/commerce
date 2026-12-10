import { useEffect, useState } from "react";
import { NUMBER, TABLE, TH } from "../../ui/ui";
import { useTranslation } from "react-i18next";
import { ShowMore } from "../../ui/ShowMore";
import { usePagedList } from "../../usePagedList";
import { fetchOrders, startReturn } from "./orderApi";
import { useAction } from "../../useAction";
import { OrderRows } from "./OrderRows";

const RETURN_REFRESH_MS = 1000;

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
  // Reloads whether or not the return was accepted, as after any other action
  const returns = useAction(onError, list.reload);

  // A return is finished by the other contexts after the request, so the orders reload until
  // every return has got to the end
  const unfinished =
    state.status === "loaded" &&
    state.items.some((order) =>
      order.returns.some((orderReturn) => orderReturn.status === "STARTED" || orderReturn.status === "RESTOCKED"),
    );
  // Counts each reload that's ended, worked or not, so one that fails still sets the next. A failed
  // reload leaves the list as it was, so waiting on the list alone would stop for good.
  const [polls, setPolls] = useState(0);
  useEffect(() => {
    if (!unfinished) {
      return;
    }
    const timer = setTimeout(() => {
      list.reload()
        .catch((error: Error) => onError(error.message))
        .finally(() => setPolls((count) => count + 1));
    }, RETURN_REFRESH_MS);
    return () => clearTimeout(timer);
  }, [unfinished, polls]);

  // The form and its focused button go away, so focus goes back to the button that opened it
  function closeReturn(orderId: string) {
    setReturningId(null);
    requestAnimationFrame(() => document.getElementById(`return-${orderId}`)?.focus());
  }

  function submitReturn(orderId: string, lines: { productId: string; quantity: number }[]) {
    void returns.run(async () => {
      await startReturn(orderId, requestId, lines);
      closeReturn(orderId);
    });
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
                disabled={returns.running}
                onOpenReturn={() => {
                  setReturningId(order.id);
                  setRequestId(crypto.randomUUID());
                }}
                onCancelReturn={() => closeReturn(order.id)}
                onSubmitReturn={(lines) => submitReturn(order.id, lines)}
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
