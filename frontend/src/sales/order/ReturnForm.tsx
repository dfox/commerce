import { useState, type FormEvent } from "react";
import { ACTIONS, INPUT, LABEL } from "../../ui/ui";
import { useTranslation } from "react-i18next";
import { ActionButton, buttonClass } from "../../ui/ActionButton";
import type { Order } from "./types";
import i18n from "../../i18n";

export function ReturnForm({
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
