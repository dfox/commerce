import { NUMBER, TD } from "../../ui/ui";
import { useTranslation } from "react-i18next";
import { ActionButton } from "../../ui/ActionButton";
import { EntityLink } from "../../events/EntityLink";
import { formatMoney } from "../../money";
import { ProductPhoto } from "../../catalog/published/ProductPhoto";
import type { Order } from "./types";
import i18n from "../../i18n";
import { ReturnsTable } from "./ReturnsTable";
import { ReturnForm } from "./ReturnForm";

export function OrderRows({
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
