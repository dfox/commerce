import { HEADING, NUMBER, TABLE, TD, TH } from "../../ui/ui";
import { useTranslation } from "react-i18next";
import { formatMoney } from "../../money";
import type { Order, ReturnStatus } from "./types";
import i18n from "../../i18n";

export function ReturnsTable({ order }: { order: Order }) {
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
