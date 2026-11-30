import { useState } from "react";
import { useTranslation } from "react-i18next";
import { ActionButton } from "../../ui/ActionButton";
import i18n from "../../i18n";
import { ACTIONS, HEADING, INPUT, LABEL, PANEL } from "../../ui/ui";
import type { AdminProduct } from "./types";
import { changeStock } from "./adminProductApi";
import type { RunAction } from "../../useAction";

export function StockControls({
  product,
  disabled,
  run,
}: {
  product: AdminProduct;
  disabled: boolean;
  run: RunAction;
}) {
  const { t } = useTranslation();
  const [quantity, setQuantity] = useState("");

  function change(kind: "receive" | "remove") {
    void run(async () => {
      const parsed = Number(quantity);
      if (!Number.isInteger(parsed)) {
        throw new Error(i18n.t("errors.invalidQuantity", { quantity }));
      }
      await changeStock(product.id, kind, parsed);
      setQuantity("");
    });
  }

  return (
    <div className={PANEL}>
      <h3 className={HEADING}>{t("admin.stock")}</h3>
      <dl className="m-0 grid grid-cols-3 gap-4">
        <div><dt className="text-sm text-muted">{t("admin.onHand")}</dt><dd className="m-0 text-2xl">{product.stock.onHand}</dd></div>
        <div><dt className="text-sm text-muted">{t("admin.reserved")}</dt><dd className="m-0 text-2xl">{product.stock.reserved}</dd></div>
        <div><dt className="text-sm text-muted">{t("products.available")}</dt><dd className="m-0 text-2xl">{product.stock.available}</dd></div>
      </dl>
      <label className={LABEL}>
        {t("admin.quantity")}
        <input
          className={`${INPUT} w-32`}
          type="number"
          min={1}
          step={1}
          value={quantity}
          onChange={(event) => setQuantity(event.target.value)}
        />
      </label>
      <div className={ACTIONS}>
        <ActionButton variant="small" disabled={disabled} onClick={() => change("receive")}>
          {t("admin.receive")}
        </ActionButton>
        <ActionButton variant="small" disabled={disabled} onClick={() => change("remove")}>
          {t("admin.remove")}
        </ActionButton>
      </div>
    </div>
  );
}
