import { useEffect, useRef } from "react";
import { useTranslation } from "react-i18next";
import { ActionButton } from "../../ui/ActionButton";
import { formatMoney } from "../../money";
import { describeChange } from "../../catalog/published/productChange";
import { productPath } from "../../catalog/published/product";
import type { CartItem } from "./types";

/**
 * The cart's items, newest first, each with what's changed about it and the buttons that change
 * it. It says which was pressed, and the page decides what happens.
 */
export function CartItems({
  items,
  canUpdate,
  onIncrease,
  onDecrease,
  onRemove,
  onAcknowledge,
}: {
  items: CartItem[];
  canUpdate: boolean;
  onIncrease: (item: CartItem) => void;
  onDecrease: (item: CartItem) => void;
  onRemove: (item: CartItem) => void;
  onAcknowledge: (item: CartItem) => void;
}) {
  const { t, i18n } = useTranslation();
  const listRef = useRef<HTMLUListElement>(null);
  const emptyRef = useRef<HTMLParagraphElement>(null);
  const removing = useRef<{ productId: string; index: number } | null>(null);
  const acknowledging = useRef<string | null>(null);
  // What the effects below look at, which items are there and whether each has changes. The page
  // passes a new array each time it renders, such as when an action starts, and an effect that ran
  // then would find the item still there and forget it before the reloaded cart arrives.
  const shown = items.map((item) => `${item.productId}:${item.changes.length}`).join(",");

  // A removed item takes its focused button with it, so focus moves to the item that
  // replaced it, or the last item, or the empty message if there are none left
  useEffect(() => {
    const removed = removing.current;
    removing.current = null;
    if (!removed || items.some((item) => item.productId === removed.productId)) {
      return;
    }

    const buttons = listRef.current?.querySelectorAll<HTMLButtonElement>("[data-remove]");
    const target = buttons?.[Math.min(removed.index, buttons.length - 1)] ?? emptyRef.current;
    target?.focus();
  }, [shown]);

  // Acknowledging removes the notice and its focused button, so focus moves to the item's name.
  // If the notice is still there, such as after a failure, the button keeps focus.
  useEffect(() => {
    const productId = acknowledging.current;
    acknowledging.current = null;
    if (items.some((item) => item.productId === productId && item.changes.length === 0)) {
      document.getElementById(`item-${productId}`)?.focus();
    }
  }, [shown]);

  if (items.length === 0) {
    return <p ref={emptyRef} tabIndex={-1} className="m-0">{t("cart.empty")}</p>;
  }

  // The server keeps items in the order they were added, so this shows the last added first.
  // updatedAt isn't used because rows would jump to the top whenever a quantity changed.
  const newestFirst = [...items].reverse();

  return (
    <ul ref={listRef} className="m-0 list-none border-x-0 border-b-0 border-t border-solid border-line p-0">
      {newestFirst.map((item, index) => (
        <li
          key={item.productId}
          className="grid grid-cols-[5rem_minmax(0,1fr)] gap-x-6 gap-y-4 border-x-0 border-b border-t-0 border-solid border-line py-6 sm:grid-cols-[7rem_minmax(0,1fr)_auto]"
        >
          {/* The name's link says where it goes, so this one is left out of the tab order and reading order */}
          <a href={productPath(item.productId)} tabIndex={-1} aria-hidden="true" className="block self-start bg-surface">
            {item.photos.length > 0 ? (
              <img className="block aspect-square w-full object-cover" src={item.photos[0].url} alt="" />
            ) : (
              <span className="block aspect-square w-full" />
            )}
          </a>
          <div className="flex flex-col gap-1">
            <h2 id={`item-${item.productId}`} tabIndex={-1} className="m-0 text-base font-medium">
              <a href={productPath(item.productId)} className="text-ink no-underline hover:text-accent">{item.name}</a>
            </h2>
            <p className="m-0 text-sm text-muted">{item.sku}</p>
            <p className="m-0 text-sm text-muted">{t("cart.unitPrice", { price: formatMoney(item.unitPrice) })}</p>
            <p className="m-0 text-sm text-muted">
              {t("cart.updated", { date: new Date(item.updatedAt).toLocaleString(i18n.language) })}
            </p>
            {item.changes.length > 0 && (
              <div className="mt-3 flex flex-col items-start gap-2 border-x-0 border-y-0 border-l-2 border-solid border-accent bg-surface p-4 text-sm">
                <p id={`changes-${item.productId}`} className="m-0">{t("cart.changes.title")}</p>
                <ul aria-labelledby={`changes-${item.productId}`} className="m-0 list-disc pl-5">
                  {item.changes.map((change) => (
                    <li key={change.type}>{describeChange(change)}</li>
                  ))}
                </ul>
                <ActionButton
                  variant="small"
                  disabled={!canUpdate}
                  aria-label={t("cart.changes.dismissItem", { name: item.name })}
                  onClick={() => {
                    acknowledging.current = item.productId;
                    onAcknowledge(item);
                  }}
                >
                  {t("cart.changes.dismiss")}
                </ActionButton>
              </div>
            )}
          </div>
          <div className="col-start-2 flex flex-wrap items-center gap-4 sm:col-start-3 sm:flex-col sm:items-end">
            <strong className="text-lg font-medium">{formatMoney(item.lineTotal)}</strong>
            <span className="flex items-center gap-3">
              <ActionButton
                variant="small"
                // The server rejects a quantity of 0, so the remove button handles the last one
                disabled={!canUpdate || item.quantity <= 1}
                aria-label={t("cart.decreaseQuantity", { name: item.name })}
                onClick={() => onDecrease(item)}
              >
                −
              </ActionButton>
              <span className="min-w-6 text-center">{item.quantity}</span>
              <ActionButton
                variant="small"
                // The server would reject more than is available, and it still decides
                disabled={!canUpdate}
                aria-label={t("cart.increaseQuantity", { name: item.name })}
                onClick={() => onIncrease(item)}
              >
                +
              </ActionButton>
            </span>
            <ActionButton
              data-remove
              variant="quiet"
              disabled={!canUpdate}
              aria-label={t("cart.removeItem", { name: item.name })}
              onClick={() => {
                removing.current = { productId: item.productId, index };
                onRemove(item);
              }}
            >
              {t("cart.remove")}
            </ActionButton>
          </div>
        </li>
      ))}
    </ul>
  );
}
