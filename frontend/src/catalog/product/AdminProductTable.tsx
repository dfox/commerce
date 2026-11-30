import type { Ref } from "react";
import { useTranslation } from "react-i18next";
import { ActionButton } from "../../ui/ActionButton";
import { formatMoney } from "../../money";
import { ProductPhoto } from "../published/ProductPhoto";
import { NUMBER, TABLE, TD, TH } from "../../ui/ui";
import type { AdminProduct } from "./types";

export function AdminProductTable({
  ref,
  products,
  selectedId,
  onEdit,
}: {
  ref: Ref<HTMLTableElement>;
  products: AdminProduct[];
  selectedId?: string;
  onEdit: (id: string) => void;
}) {
  const { t } = useTranslation();

  return (
    <div className="overflow-x-auto">
      <table ref={ref} className={TABLE}>
        <thead>
          <tr>
            <th scope="col" className={TH}><span className="sr-only">{t("products.photo")}</span></th>
            <th scope="col" className={TH}>{t("products.sku")}</th>
            <th scope="col" className={TH}>{t("products.name")}</th>
            <th scope="col" className={`${TH} ${NUMBER}`}>{t("products.price")}</th>
            <th scope="col" className={`${TH} ${NUMBER}`}>{t("admin.onHand")}</th>
            <th scope="col" className={`${TH} ${NUMBER}`}>{t("admin.reserved")}</th>
            <th scope="col" className={`${TH} ${NUMBER}`}>{t("products.available")}</th>
            <th scope="col" className={TH}><span className="sr-only">{t("products.actions")}</span></th>
          </tr>
        </thead>
        <tbody>
          {products.map((product) => (
            <tr
              key={product.id}
              className={product.id === selectedId ? "bg-surface" : undefined}
              aria-current={product.id === selectedId ? "true" : undefined}
            >
              <td className={TD}><ProductPhoto photo={product.photos[0]} /></td>
              <td className={`${TD} text-muted`}>{product.sku}</td>
              <td className={TD}>{product.name}</td>
              <td className={`${TD} ${NUMBER}`}>{formatMoney(product.price)}</td>
              <td className={`${TD} ${NUMBER}`}>{product.stock.onHand}</td>
              <td className={`${TD} ${NUMBER}`}>{product.stock.reserved}</td>
              <td className={`${TD} ${NUMBER}`}>{product.stock.available}</td>
              <td className={`${TD} ${NUMBER}`}>
                <ActionButton
                  variant="small"
                  aria-label={t("admin.editItem", { name: product.name })}
                  onClick={() => onEdit(product.id)}
                >
                  {t("admin.edit")}
                </ActionButton>
              </td>
            </tr>
          ))}
        </tbody>
      </table>
    </div>
  );
}
