import { useTranslation } from "react-i18next";
import { ActionButton } from "../../ui/ActionButton";
import { formatMoney } from "../../money";
import { ACTIONS } from "../../ui/ui";
import type { AdminFamily, AdminFamilyProduct } from "./types";
import { addFamilyProduct } from "./adminFamilyApi";
import type { RunAction } from "../../useAction";

export function FamilyProducts({
  family,
  productId,
  disabled,
  run,
  onEdit,
}: {
  family: AdminFamily;
  productId: string;
  disabled: boolean;
  run: RunAction;
  onEdit: (productId: string) => void;
}) {
  const { t } = useTranslation();
  const describe = (product: AdminFamilyProduct) =>
    family.attributes.map(({ attributeId }) => product.values[attributeId]).join(", ");

  return (
    <ul className="m-0 flex list-none flex-col gap-2 p-0" aria-label={t("admin.variants")}>
      {family.products.map((product) => (
        <li key={product.id} className="flex flex-wrap items-center justify-between gap-3 text-sm">
          <span className={product.id === productId ? "font-medium" : undefined}>
            {describe(product)} <span className="text-muted">{`${product.sku} · ${formatMoney(product.price)}`}</span>
          </span>
          <span className={ACTIONS}>
            {!product.joined && (
              <ActionButton
                variant="small"
                disabled={disabled}
                aria-label={t("admin.finishAddingItem", { name: product.name })}
                onClick={() =>
                  void run(() =>
                    addFamilyProduct(
                      family,
                      product.sku,
                      family.attributes.map(({ attributeId }) => ({ attributeId, value: product.values[attributeId] })),
                    ),
                  )
                }
              >
                {t("admin.finishAdding")}
              </ActionButton>
            )}
            {product.id !== productId && (
              <ActionButton
                variant="small"
                aria-label={t("admin.editItem", { name: product.name })}
                onClick={() => onEdit(product.id)}
              >
                {t("admin.edit")}
              </ActionButton>
            )}
          </span>
        </li>
      ))}
    </ul>
  );
}
