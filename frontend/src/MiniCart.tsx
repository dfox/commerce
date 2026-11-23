import { useEffect, useId, useRef, useState } from "react";
import { Trans, useTranslation } from "react-i18next";
import { ActionButton, buttonClass } from "./ActionButton";
import type { Checkout } from "./checkout";
import { formatMoney } from "./money";
import { productPath } from "./products";
import type { CartState } from "./useShopperCart";

/** Where the whole cart is, with the checkout's timer and payment */
export const CART_PAGE = "/cart.html";

/**
 * The header's cart button, which opens a summary of the cart below it: each item's quantity and
 * line total, the total, and the way to the cart's page or to a checkout. Escape, or a click
 * outside, closes it, and Escape gives focus back to the button. The count is announced when it
 * changes, since an item added from a list shows nowhere else on the page.
 */
export function MiniCart({
  cart,
  checkout,
  canCheckout,
  onCheckout,
}: {
  cart: CartState;
  checkout: Checkout | null;
  canCheckout: boolean;
  onCheckout: () => void;
}) {
  const { t } = useTranslation();
  const [open, setOpen] = useState(false);
  const containerRef = useRef<HTMLDivElement>(null);
  const buttonRef = useRef<HTMLButtonElement>(null);
  const panelId = useId();

  useEffect(() => {
    if (!open) {
      return;
    }
    function onKeyDown(event: KeyboardEvent) {
      if (event.key === "Escape") {
        setOpen(false);
        buttonRef.current?.focus();
      }
    }
    function onPointerDown(event: PointerEvent) {
      if (!containerRef.current?.contains(event.target as Node)) {
        setOpen(false);
      }
    }
    document.addEventListener("keydown", onKeyDown);
    document.addEventListener("pointerdown", onPointerDown);
    return () => {
      document.removeEventListener("keydown", onKeyDown);
      document.removeEventListener("pointerdown", onPointerDown);
    };
  }, [open]);

  const count = cart.status === "loaded" ? cart.cart.items.reduce((sum, item) => sum + item.quantity, 0) : null;

  return (
    <div ref={containerRef} className="relative">
      <button
        ref={buttonRef}
        type="button"
        aria-expanded={open}
        aria-controls={panelId}
        className="cursor-pointer border-0 bg-transparent p-0 font-sans text-xs font-medium uppercase tracking-widest text-ink hover:text-accent"
        onClick={() => setOpen(!open)}
      >
        {count === null ? t("header.cartLoading") : t("header.cart", { count })}
      </button>
      <span role="status" className="sr-only">
        {count === null ? "" : t("miniCart.count", { count })}
      </span>
      {open && (
        <div
          id={panelId}
          className="absolute right-0 top-full z-20 mt-4 flex w-80 max-w-[calc(100vw-2rem)] flex-col gap-4 border border-solid border-line bg-canvas p-6 text-sm font-normal normal-case tracking-normal shadow-lg"
        >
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
        </div>
      )}
    </div>
  );
}
