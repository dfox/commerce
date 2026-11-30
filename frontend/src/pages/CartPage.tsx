import { useEffect, useRef, useState } from "react";
import { Trans, useTranslation } from "react-i18next";
import { ActionButton } from "../ui/ActionButton";
import { acknowledgeCartItemChanges, addCartItem, removeCartItem, setCartItemQuantity } from "../sales/cart/cartApi";
import { EXPIRY_RECHECK_MS, TEST_CARDS, withCheckoutPrices } from "../sales/checkout/checkout";
import { ErrorBands, useErrorBands } from "../ui/ErrorBands";
import { formatMoney } from "../money";
import { describeChange } from "../catalog/product/productChange";
import { productPath } from "../catalog/product/product";
import { ShopHeader } from "./ShopHeader";
import { useShopperCart } from "../sales/cart/useShopperCart";
import type { CartItem } from "../sales/cart/types";
import type { Checkout } from "../sales/checkout/types";
import type { Money } from "../types";
import { cancelCheckout, completeCheckout, startCheckout } from "../sales/checkout/checkoutApi";

/**
 * The whole cart, at `cart.html`: each item, with what's changed about it since it was added and
 * its quantity, and the cart's total with the checkout, whose timer and payment are here. Every
 * action reloads the cart and its checkout, whether or not it worked.
 */
export function CartPage() {
  const { t } = useTranslation();
  const { errors, showError, dismissError } = useErrorBands();
  const shopper = useShopperCart(showError);
  const { state, checkout } = shopper;
  const [updating, setUpdating] = useState(false);
  const [notice, setNotice] = useState<string | null>(null);

  useEffect(() => {
    document.title = t("cart.title");
  }, [t]);

  // Reloads whether or not the action worked, because a failure usually means that the page
  // was out of date. For example, the checkout may have expired or stock may have run out.
  async function runAction(action: () => Promise<void>) {
    setUpdating(true);
    setNotice(null);

    try {
      await action();
    } catch (error) {
      showError((error as Error).message);
    }

    try {
      await shopper.reload();
    } catch (error) {
      showError((error as Error).message);
    } finally {
      setUpdating(false);
    }
  }

  // The cart's controls are only enabled once it has loaded, so there's always a cart to change
  function runCartAction(action: (cartId: string) => Promise<void>) {
    if (state.status === "loaded") {
      const id = state.cart.id;
      void runAction(() => action(id));
    }
  }

  // Clocks can differ, so the server decides whether the checkout has really expired. If an
  // action is running, it will reload when it finishes.
  async function onExpired() {
    if (updating) {
      return;
    }
    try {
      if ((await shopper.reload()) === null) {
        setNotice(t("checkout.expired"));
      }
    } catch (error) {
      showError((error as Error).message);
    }
  }

  const canUpdate = state.status === "loaded" && !updating && checkout === null;

  return (
    <>
      <ErrorBands errors={errors} onDismiss={dismissError} />
      <ShopHeader
        cart={state}
        checkout={checkout}
        canCheckout={canUpdate}
        onCheckout={() => runCartAction(startCheckout)}
      />
      <main className="mx-auto block h-auto max-w-7xl px-4 py-8 sm:px-6">
        <h1 className="m-0 mb-6 text-3xl font-semibold md:text-5xl">{t("cart.title")}</h1>
        {/* In the page from the start, so that a notice added to it is announced */}
        <p role="status" className="m-0 mb-6 empty:hidden">
          {notice && (
            <>
              {notice} <a href="/" className="text-ink">{t("cartPage.continueShopping")}</a>
            </>
          )}
        </p>
        {state.status === "loading" && <p>{t("loading")}</p>}
        {state.status === "error" && <p>{state.message}</p>}
        {state.status === "loaded" && (
          <div className="grid grid-cols-1 gap-12 lg:grid-cols-[minmax(0,1fr)_24rem]">
            <CartItems
              items={withCheckoutPrices(state.cart.items, checkout)}
              canUpdate={canUpdate}
              onIncrease={(item) => runCartAction((id) => addCartItem(id, item.productId))}
              onDecrease={(item) => runCartAction((id) => setCartItemQuantity(id, item.productId, item.quantity - 1))}
              onRemove={(item) => runCartAction((id) => removeCartItem(id, item.productId))}
              onAcknowledge={(item) => runCartAction((id) => acknowledgeCartItemChanges(id, item))}
            />
            <aside className="flex flex-col gap-5 self-start bg-surface p-8 lg:sticky lg:top-28">
              <h2 className="m-0 text-xs font-medium uppercase tracking-widest text-muted">{t("cartPage.summary")}</h2>
              {checkout === null && state.cart.items.length > 0 && (
                <>
                  <CheckoutTotal total={state.cart.total} />
                  <ActionButton variant="primary" disabled={!canUpdate} onClick={() => runCartAction(startCheckout)}>
                    {t("checkout.start")}
                  </ActionButton>
                </>
              )}
              {checkout === null && state.cart.items.length === 0 && (
                <a href="/" className="text-ink">{t("cartPage.continueShopping")}</a>
              )}
              {checkout !== null && (
                <CheckoutPanel
                  key={checkout.id}
                  checkout={checkout}
                  disabled={updating}
                  onExpired={onExpired}
                  onPlaceOrder={(paymentMethod) =>
                    runAction(async () => {
                      await completeCheckout(checkout.id, paymentMethod);
                      setNotice(t("checkout.orderPlaced"));
                    })
                  }
                  onCancel={() => runAction(() => cancelCheckout(checkout.id))}
                />
              )}
            </aside>
          </div>
        )}
      </main>
    </>
  );
}

function formatRemaining(milliseconds: number): string {
  const seconds = Math.ceil(Math.max(milliseconds, 0) / 1000);
  return `${Math.floor(seconds / 60)}:${String(seconds % 60).padStart(2, "0")}`;
}

function CheckoutTotal({ total }: { total: Money }) {
  return (
    <p className="m-0 text-lg">
      <Trans i18nKey="checkout.total" values={{ total: formatMoney(total) }} components={{ strong: <strong /> }} />
    </p>
  );
}

function CheckoutPanel({
  checkout,
  disabled,
  onExpired,
  onPlaceOrder,
  onCancel,
}: {
  checkout: Checkout;
  disabled: boolean;
  onExpired: () => void;
  onPlaceOrder: (paymentMethod: string) => void;
  onCancel: () => void;
}) {
  const { t } = useTranslation();
  const [now, setNow] = useState(Date.now);
  // A declined card leaves the checkout open, so the shopper can pick another and try again
  const [card, setCard] = useState<string>(TEST_CARDS[0].token);

  useEffect(() => {
    const timer = setInterval(() => setNow(Date.now()), 1000);
    return () => clearInterval(timer);
  }, []);

  const remaining = Date.parse(checkout.expiresAt) - now;
  const expired = remaining <= 0;

  // The interval outlives the render it was made in, so it calls the latest onExpired, which
  // knows whether an action is running
  const latestOnExpired = useRef(onExpired);
  latestOnExpired.current = onExpired;

  // Asks until the server agrees it has expired, which unmounts the panel and stops the asking
  useEffect(() => {
    if (!expired) {
      return;
    }
    latestOnExpired.current();
    const timer = setInterval(() => latestOnExpired.current(), EXPIRY_RECHECK_MS);
    return () => clearInterval(timer);
  }, [expired]);

  return (
    <>
      <CheckoutTotal total={checkout.total} />
      <p className="m-0 text-muted">
        <Trans
          i18nKey="checkout.reservedFor"
          values={{ remaining: formatRemaining(remaining) }}
          components={{ strong: <strong className="text-ink" /> }}
        />
      </p>
      <label className="flex flex-col gap-2 text-xs font-medium uppercase tracking-widest text-muted">
        {t("checkout.card")}
        <select
          value={card}
          className="border border-solid border-line bg-canvas px-3 py-3 font-sans text-base normal-case tracking-normal text-ink"
          onChange={(event) => setCard(event.target.value)}
        >
          {TEST_CARDS.map(({ token, label }) => (
            <option key={token} value={token}>
              {t(label)}
            </option>
          ))}
        </select>
      </label>
      <ActionButton variant="primary" disabled={disabled} onClick={() => onPlaceOrder(card)}>
        {t("checkout.placeOrder")}
      </ActionButton>
      <ActionButton variant="quiet" className="self-center" disabled={disabled} onClick={onCancel}>
        {t("checkout.cancel")}
      </ActionButton>
    </>
  );
}

function CartItems({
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
  }, [items]);

  // Acknowledging removes the notice and its focused button, so focus moves to the item's name.
  // If the notice is still there, such as after a failure, the button keeps focus.
  useEffect(() => {
    const productId = acknowledging.current;
    acknowledging.current = null;
    if (items.some((item) => item.productId === productId && item.changes.length === 0)) {
      document.getElementById(`item-${productId}`)?.focus();
    }
  }, [items]);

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
