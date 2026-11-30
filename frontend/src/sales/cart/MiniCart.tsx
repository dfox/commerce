import { useEffect, useId, useRef, useState } from "react";
import { useTranslation } from "react-i18next";
import type { Added } from "./useAdded";
import type { CartState } from "./cartState";
import type { Checkout } from "../checkout/types";
import { AddedPanel } from "./AddedPanel";
import { CartSummaryPanel } from "./CartSummaryPanel";

// Long enough to read, while short enough not to sit over the page as the shopper carries on
const ADDED_MS = 4000;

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
      {showingAdded !== null && addedItem && !open && cart.status === "loaded" && (
        <AddedPanel
          ref={addedRef}
          item={addedItem}
          total={cart.cart.total}
          canCheckout={canCheckout}
          onCheckout={onCheckout}
          onHold={setHolding}
        />
      )}
      {open && <CartSummaryPanel id={panelId} cart={cart} checkout={checkout} canCheckout={canCheckout} onCheckout={onCheckout} />}
    </div>
  );
}
