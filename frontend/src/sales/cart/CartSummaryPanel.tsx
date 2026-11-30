import { Trans, useTranslation } from "react-i18next";
import { ActionButton, buttonClass } from "../../ui/ActionButton";
import { DropdownPanel } from "../../ui/DropdownPanel";
import { formatMoney } from "../../money";
import { productPath } from "../../catalog/published/product";
import { CART_PAGE } from "./cartPage";
import type { CartState } from "./cartState";
import type { Checkout } from "../checkout/types";

/**
 * The cart in brief: each item's quantity and line total, whether any has changed, the total, and
 * the way to the cart's page or to a checkout, or to the payment of the checkout there is
 */
export function CartSummaryPanel({
  id,
  cart,
  checkout,
  canCheckout,
  onCheckout,
}: {
  id: string;
  cart: CartState;
  checkout: Checkout | null;
  canCheckout: boolean;
  onCheckout: () => void;
}) {
  const { t } = useTranslation();

  return (
    <DropdownPanel id={id}>
      <h2 className="m-0 text-xs font-medium uppercase tracking-widest text-muted">{t("cart.title")}</h2>
      {cart.status === "loading" && <p className="m-0">{t("loading")}</p>}
      {cart.status === "error" && <p className="m-0">{cart.message}</p>}
      {cart.status === "loaded" && cart.cart.items.length === 0 && <p className="m-0">{t("cart.empty")}</p>}
      {cart.status === "loaded" && cart.cart.items.length > 0 && (
        <>
          <ul className="m-0 flex max-h-72 list-none flex-col gap-3 overflow-y-auto p-0">
            {cart.cart.items.map((item) => (
              <li key={item.productId} className="flex items-baseline gap-3">
                <a href={productPath(item.productId)} className="flex-1 text-ink no-underline hover:text-accent">
                  {item.name}
                </a>
                <span className="text-muted">{t("cart.summaryQuantity", { quantity: item.quantity })}</span>
                <span className="whitespace-nowrap">{formatMoney(item.lineTotal)}</span>
              </li>
            ))}
          </ul>
          {cart.cart.items.some((item) => item.changes.length > 0) && (
            <p className="m-0 text-accent">{t("cart.summaryChanges")}</p>
          )}
          <p className="m-0 border-x-0 border-b-0 border-t border-solid border-line pt-4">
            <Trans i18nKey="checkout.total" values={{ total: formatMoney(cart.cart.total) }} components={{ strong: <strong /> }} />
          </p>
        </>
      )}
      {checkout !== null ? (
        <>
          <p className="m-0 text-muted">{t("miniCart.checkoutOpen")}</p>
          <a href={CART_PAGE} className={`${buttonClass("primary")} no-underline`}>{t("miniCart.continueToPayment")}</a>
        </>
      ) : (
        <div className="flex flex-col gap-3">
          <a href={CART_PAGE} className={`${buttonClass("secondary")} no-underline`}>{t("miniCart.viewCart")}</a>
          {cart.status === "loaded" && cart.cart.items.length > 0 && (
            <ActionButton variant="primary" disabled={!canCheckout} onClick={onCheckout}>
              {t("checkout.start")}
            </ActionButton>
          )}
        </div>
      )}
    </DropdownPanel>
  );
}
