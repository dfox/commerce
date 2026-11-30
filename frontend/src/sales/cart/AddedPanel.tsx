import type { Ref } from "react";
import { Trans, useTranslation } from "react-i18next";
import { ActionButton, buttonClass } from "../../ui/ActionButton";
import { DropdownPanel } from "../../ui/DropdownPanel";
import { formatMoney } from "../../money";
import { productPath } from "../../catalog/published/product";
import { CART_PAGE } from "./cartPage";
import type { CartItem } from "./types";
import type { Money } from "../../types";

/**
 * What was just added, with how many the cart holds of it and the cart's total, and the way to the
 * cart or a checkout. It says through `onHold` whether the pointer is over it or focus is in it,
 * which keeps it open.
 */
export function AddedPanel({
  ref,
  item,
  total,
  canCheckout,
  onCheckout,
  onHold,
}: {
  ref: Ref<HTMLDivElement>;
  item: CartItem;
  total: Money;
  canCheckout: boolean;
  onCheckout: () => void;
  onHold: (holding: boolean) => void;
}) {
  const { t } = useTranslation();

  return (
    <DropdownPanel
      ref={ref}
      className="motion-safe:animate-drop-in"
      onPointerEnter={() => onHold(true)}
      onPointerLeave={() => onHold(false)}
      onFocus={() => onHold(true)}
      onBlur={(event) => {
        if (!event.currentTarget.contains(event.relatedTarget as Node | null)) {
          onHold(false);
        }
      }}
    >
      <p className="m-0 text-xs font-medium uppercase tracking-widest text-accent">{t("miniCart.added")}</p>
      <div className="flex items-center gap-4">
        {item.photos.length > 0 ? (
          <img className="block aspect-square w-16 flex-none bg-surface object-cover" src={item.photos[0].url} alt="" />
        ) : (
          <span className="block aspect-square w-16 flex-none bg-surface" />
        )}
        <div className="flex flex-col gap-1">
          <a href={productPath(item.productId)} className="font-medium text-ink no-underline hover:text-accent">
            {item.name}
          </a>
          <span className="text-muted">{t("products.countInCart", { count: item.quantity })}</span>
        </div>
      </div>
      <p className="m-0 border-x-0 border-b-0 border-t border-solid border-line pt-4">
        <Trans i18nKey="checkout.total" values={{ total: formatMoney(total) }} components={{ strong: <strong /> }} />
      </p>
      <div className="flex flex-col gap-3">
        <a href={CART_PAGE} className={`${buttonClass("secondary")} no-underline`}>{t("miniCart.viewCart")}</a>
        <ActionButton variant="primary" disabled={!canCheckout} onClick={onCheckout}>
          {t("checkout.start")}
        </ActionButton>
      </div>
    </DropdownPanel>
  );
}
