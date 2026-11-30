import { useEffect, useId, useRef, useState } from "react";
import { Trans, useTranslation } from "react-i18next";
import { ActionButton, buttonClass } from "../../ui/ActionButton";
import type { Checkout } from "../checkout/checkout";
import { formatMoney } from "../../money";
import { productPath } from "../../catalog/product/product";
import type { Added } from "./useAdded";
import type { CartState } from "./useShopperCart";

/** Where the whole cart is, with the checkout's timer and payment */
export const CART_PAGE = "/cart.html";

// Long enough to read, while short enough not to sit over the page as the shopper carries on
const ADDED_MS = 4000;

const PANEL =
  "absolute right-0 top-full z-20 mt-4 flex w-80 max-w-[calc(100vw-2rem)] flex-col gap-4 border border-solid border-line bg-canvas p-6 text-sm font-normal normal-case tracking-normal shadow-lg";

/**
 * The header's cart button, which opens a summary of the cart below it: each item's quantity and
 * line total, the total, and the way to the cart's page or to a checkout. Escape, or a click
 * outside, closes it, and Escape gives focus back to the button.
 *
 * When something is `added`, a smaller panel shows it, with how many the cart holds of it and the
 * total, and closes by itself after a few seconds, unless the pointer is over it or focus is in
 * it. It doesn't take focus, so a shopper adding several things carries on where they were, and
 * what was added is announced with the count, which is announced whenever it changes.
 */
export function MiniCart({
  cart,
  checkout,
  canCheckout,
  added,
  onCheckout,
}: {
  cart: CartState;
  checkout: Checkout | null;
  canCheckout: boolean;
  added: Added | null;
  onCheckout: () => void;
}) {
  const { t } = useTranslation();
  const [open, setOpen] = useState(false);
  const [showingAdded, setShowingAdded] = useState<Added | null>(null);
  // Whether the pointer is over the added panel or focus is in it, which keeps it open
  const [holding, setHolding] = useState(false);
  const addedRef = useRef<HTMLDivElement>(null);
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

  // The cart's own panel shows what was added already, so this only shows while it's closed
  useEffect(() => {
    if (added !== null && !open) {
      setShowingAdded(added);
      setHolding(false);
    }
  }, [added?.at]);

  useEffect(() => {
    if (showingAdded === null || holding) {
      return;
    }
    const timer = setTimeout(() => setShowingAdded(null), ADDED_MS);
    return () => clearTimeout(timer);
  }, [showingAdded, holding]);

  useEffect(() => {
    if (showingAdded === null) {
      return;
    }
    function onKeyDown(event: KeyboardEvent) {
      if (event.key === "Escape") {
        // Focus would go with the panel, so it goes to the cart button instead
        if (addedRef.current?.contains(document.activeElement)) {
          buttonRef.current?.focus();
        }
        setShowingAdded(null);
      }
    }
    document.addEventListener("keydown", onKeyDown);
    return () => document.removeEventListener("keydown", onKeyDown);
  }, [showingAdded]);

  const count = cart.status === "loaded" ? cart.cart.items.reduce((sum, item) => sum + item.quantity, 0) : null;
  const addedItem =
    cart.status === "loaded" && showingAdded !== null
      ? cart.cart.items.find((item) => item.productId === showingAdded.productId)
      : undefined;
  // Kept after the panel closes, so closing it doesn't announce anything
  const announcedItem =
    cart.status === "loaded" && added !== null ? cart.cart.items.find((item) => item.productId === added.productId) : undefined;

  return (
    <div ref={containerRef} className="relative">
      <button
        ref={buttonRef}
        type="button"
        aria-expanded={open}
        aria-controls={panelId}
        className="cursor-pointer border-0 bg-transparent p-0 font-sans text-xs font-medium uppercase tracking-widest text-ink hover:text-accent"
        onClick={() => {
          setOpen(!open);
          setShowingAdded(null);
        }}
      >
        {count === null ? t("header.cartLoading") : t("header.cart", { count })}
      </button>
      <span role="status" className="sr-only">
        {count === null
          ? ""
          : announcedItem
            ? `${t("miniCart.addedName", { name: announcedItem.name })} ${t("miniCart.count", { count })}`
            : t("miniCart.count", { count })}
      </span>
      {showingAdded !== null && addedItem && !open && (
        <div
          ref={addedRef}
          className={`${PANEL} motion-safe:animate-drop-in`}
          onPointerEnter={() => setHolding(true)}
          onPointerLeave={() => setHolding(false)}
          onFocus={() => setHolding(true)}
          onBlur={(event) => {
            if (!event.currentTarget.contains(event.relatedTarget as Node | null)) {
              setHolding(false);
            }
          }}
        >
          <p className="m-0 text-xs font-medium uppercase tracking-widest text-accent">{t("miniCart.added")}</p>
          <div className="flex items-center gap-4">
            {addedItem.photos.length > 0 ? (
              <img className="block aspect-square w-16 flex-none bg-surface object-cover" src={addedItem.photos[0].url} alt="" />
            ) : (
              <span className="block aspect-square w-16 flex-none bg-surface" />
            )}
            <div className="flex flex-col gap-1">
              <a href={productPath(addedItem.productId)} className="font-medium text-ink no-underline hover:text-accent">
                {addedItem.name}
              </a>
              <span className="text-muted">{t("products.countInCart", { count: addedItem.quantity })}</span>
            </div>
          </div>
          {cart.status === "loaded" && (
            <p className="m-0 border-x-0 border-b-0 border-t border-solid border-line pt-4">
              <Trans i18nKey="checkout.total" values={{ total: formatMoney(cart.cart.total) }} components={{ strong: <strong /> }} />
            </p>
          )}
          <div className="flex flex-col gap-3">
            <a href={CART_PAGE} className={`${buttonClass("secondary")} no-underline`}>{t("miniCart.viewCart")}</a>
            <ActionButton variant="primary" disabled={!canCheckout} onClick={onCheckout}>
              {t("checkout.start")}
            </ActionButton>
          </div>
        </div>
      )}
      {open && (
        <div id={panelId} className={PANEL}>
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
