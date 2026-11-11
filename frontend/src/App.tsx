import { useEffect, useRef, useState } from "react";
import { Trans, useTranslation } from "react-i18next";
import { ActionButton } from "./ActionButton";
import { httpError, responseError } from "./apiError";
import { ErrorBands, useErrorBands } from "./ErrorBands";
import { EventLog } from "./EventLog";
import i18n, { apiFetch } from "./i18n";
import { formatMoney, type Money } from "./money";
import { PageHeader } from "./PageHeader";
import { describeChange, type ProductChange } from "./productChange";
import { ProductList, useProducts } from "./ProductList";

// The cart seeded by Dependencies.kt on the server
const CART_ID = "9044d7c4-7bea-4370-b9a5-cb6461b67ca2";

type CartItem = {
  productId: string;
  // The product's current version, sent back to acknowledge the changes shown with it
  productVersion: number;
  sku: string;
  name: string;
  description: string;
  quantity: number;
  unitPrice: Money;
  lineTotal: Money;
  updatedAt: string;
  // What's different about the product since it was added or last acknowledged
  changes: ProductChange[];
};

type Cart = {
  id: string;
  items: CartItem[];
  total: Money;
};

type CartState =
  | { status: "loading" }
  | { status: "error"; message: string }
  | { status: "loaded"; cart: Cart };

type Checkout = {
  id: string;
  cartId: string;
  status: string;
  expiresAt: string;
  items: { productId: string; unitPrice: Money; lineTotal: Money }[];
  total: Money;
};

/** During a checkout, shows the prices it fixed so that the rows add up to its total */
function withCheckoutPrices(items: CartItem[], checkout: Checkout | null): CartItem[] {
  return items.map((item) => {
    const line = checkout?.items.find(({ productId }) => productId === item.productId);
    return line ? { ...item, unitPrice: line.unitPrice, lineTotal: line.lineTotal } : item;
  });
}

async function fetchCart(id: string, signal?: AbortSignal): Promise<Cart> {
  const response = await apiFetch(`/cart/${id}`, { signal });
  if (!response.ok) {
    throw await responseError(response, i18n.t("errors.loadCart"));
  }
  return response.json();
}

async function addCartItem(id: string, productId: string): Promise<void> {
  const response = await apiFetch(`/cart/${id}/items`, {
    method: "POST",
    headers: { "Content-Type": "application/json" },
    body: JSON.stringify({ productId, quantity: 1 }),
  });
  if (!response.ok) {
    throw await responseError(response, i18n.t("errors.addItem"));
  }
}

async function setCartItemQuantity(
  id: string,
  productId: string,
  quantity: number,
): Promise<void> {
  const response = await apiFetch(`/cart/${id}/items/${productId}`, {
    method: "PATCH",
    headers: { "Content-Type": "application/json" },
    body: JSON.stringify({ quantity }),
  });
  if (!response.ok) {
    throw await responseError(response, i18n.t("errors.updateQuantity"));
  }
}

async function removeCartItem(id: string, productId: string): Promise<void> {
  const response = await apiFetch(`/cart/${id}/items/${productId}`, {
    method: "DELETE",
  });
  if (!response.ok) {
    throw await responseError(response, i18n.t("errors.removeItem"));
  }
}

// Sends the version that was shown, so a change made since then is still shown afterwards
async function acknowledgeCartItemChanges(id: string, item: CartItem): Promise<void> {
  const response = await apiFetch(`/cart/${id}/items/${item.productId}/acknowledge`, {
    method: "POST",
    headers: { "Content-Type": "application/json" },
    body: JSON.stringify({ productVersion: item.productVersion }),
  });
  if (!response.ok) {
    throw await responseError(response, i18n.t("errors.acknowledgeChanges"));
  }
}

/** The cart's active checkout, or null if it doesn't have one */
async function fetchCheckout(cartId: string, signal?: AbortSignal): Promise<Checkout | null> {
  const response = await apiFetch(`/cart/${cartId}/checkout`, { signal });
  if (response.status === 404) {
    return null;
  }
  if (!response.ok) {
    throw httpError(i18n.t("errors.loadCheckout"), response);
  }
  return response.json();
}

async function startCheckout(cartId: string): Promise<void> {
  const response = await apiFetch(`/cart/${cartId}/checkout`, { method: "POST" });
  if (!response.ok) {
    throw await responseError(response, i18n.t("errors.startCheckout"));
  }
}

// The fake processor's test cards, named after Stripe's test payment methods. A real shop would get
// a token from the vendor's own form instead, so that card details never reach the server.
const TEST_CARDS = [
  { token: "pm_card_visa", label: "checkout.cards.succeeds" },
  { token: "pm_card_chargeDeclined", label: "checkout.cards.declined" },
  { token: "pm_card_chargeDeclinedInsufficientFunds", label: "checkout.cards.insufficientFunds" },
  { token: "pm_card_chargeDeclinedExpiredCard", label: "checkout.cards.expiredCard" },
  { token: "pm_card_chargeDeclinedProcessingError", label: "checkout.cards.processingError" },
  { token: "pm_card_refundFail", label: "checkout.cards.refundFails" },
] as const;

// How often the server is asked again once the timer has run out, since its clock decides, and
// can be behind this one
const EXPIRY_RECHECK_MS = 5000;

async function completeCheckout(id: string, paymentMethod: string): Promise<void> {
  const response = await apiFetch(`/checkout/${id}/complete`, {
    method: "POST",
    headers: { "Content-Type": "application/json" },
    body: JSON.stringify({ paymentMethod }),
  });
  if (!response.ok) {
    throw await responseError(response, i18n.t("errors.placeOrder"));
  }
}

async function cancelCheckout(id: string): Promise<void> {
  const response = await apiFetch(`/checkout/${id}/cancel`, { method: "POST" });
  if (!response.ok) {
    throw await responseError(response, i18n.t("errors.cancelCheckout"));
  }
}

export function App() {
  const { t } = useTranslation();
  const [state, setState] = useState<CartState>({ status: "loading" });
  const [checkout, setCheckout] = useState<Checkout | null>(null);
  const [updating, setUpdating] = useState(false);
  const { errors, showError, dismissError } = useErrorBands();
  const [notice, setNotice] = useState<string | null>(null);
  const [productsVersion, setProductsVersion] = useState(0);
  const products = useProducts(productsVersion, showError);

  useEffect(() => {
    document.title = t("pageTitle");
  }, [t]);

  useEffect(() => {
    const controller = new AbortController();

    Promise.all([
      fetchCart(CART_ID, controller.signal),
      fetchCheckout(CART_ID, controller.signal),
    ])
      .then(([cart, checkout]) => {
        setState({ status: "loaded", cart });
        setCheckout(checkout);
      })
      .catch((error: Error) => {
        if (!controller.signal.aborted) {
          setState({ status: "error", message: error.message });
          showError(error.message);
        }
      });

    return () => controller.abort();
  }, [i18n.language]);

  /** Brings the page up to date with the server, and returns the active checkout */
  async function reload(): Promise<Checkout | null> {
    const [cart, checkout] = await Promise.all([fetchCart(CART_ID), fetchCheckout(CART_ID)]);
    setState({ status: "loaded", cart });
    setCheckout(checkout);
    setProductsVersion((version) => version + 1);
    return checkout;
  }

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
      await reload();
    } catch (error) {
      showError((error as Error).message);
    } finally {
      setUpdating(false);
    }
  }

  // Clocks can differ, so the server decides whether the checkout has really expired. If an
  // action is running, it will reload when it finishes.
  async function onExpired() {
    if (updating) {
      return;
    }
    try {
      if ((await reload()) === null) {
        setNotice(t("checkout.expired"));
      }
    } catch (error) {
      showError((error as Error).message);
    }
  }

  const canUpdate = state.status === "loaded" && !updating && checkout === null;
  const cartQuantities = new Map(
    state.status === "loaded"
      ? state.cart.items.map((item): [string, number] => [item.productId, item.quantity])
      : [],
  );
  // Empty until the products load, which leaves the cart's controls for the server to decide
  const availability = new Map(
    products.state.status === "loaded"
      ? products.state.items.map((product): [string, number] => [product.id, product.available])
      : [],
  );

  return (
    <>
      <ErrorBands errors={errors} onDismiss={dismissError} />
      <main>
        <PageHeader title={t("appName")} link={{ href: "/admin", label: t("admin.title") }} />
        <div className="columns">
          <ProductList
            list={products}
            cartQuantities={cartQuantities}
            canAdd={canUpdate}
            onAdd={(productId) => runAction(() => addCartItem(CART_ID, productId))}
          />
          <section>
            <h2>{t("cart.title")}</h2>
            {state.status === "loading" && <p>{t("loading")}</p>}
            {state.status === "error" && <p>{state.message}</p>}
            {state.status === "loaded" && (
              <div className="scrollable">
                <CartItems
                  items={withCheckoutPrices(state.cart.items, checkout)}
                  availability={availability}
                  canUpdate={canUpdate}
                  onIncrease={(item) => runAction(() => addCartItem(CART_ID, item.productId))}
                  onDecrease={(item) =>
                    runAction(() => setCartItemQuantity(CART_ID, item.productId, item.quantity - 1))
                  }
                  onRemove={(item) => runAction(() => removeCartItem(CART_ID, item.productId))}
                  onAcknowledge={(item) => runAction(() => acknowledgeCartItemChanges(CART_ID, item))}
                />
              </div>
            )}
            {state.status === "loaded" && checkout === null && state.cart.items.length > 0 && (
              <div className="checkout">
                <CheckoutTotal total={state.cart.total} />
                <ActionButton
                  disabled={!canUpdate}
                  onClick={() => runAction(() => startCheckout(CART_ID))}
                >
                  {t("checkout.start")}
                </ActionButton>
              </div>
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
            {notice && <p role="status">{notice}</p>}
          </section>
        </div>
        <EventLog />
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
    <p className="checkout-total">
      <Trans
        i18nKey="checkout.total"
        values={{ total: formatMoney(total) }}
        components={{ strong: <strong /> }}
      />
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
    <div className="checkout">
      <CheckoutTotal total={checkout.total} />
      <p className="checkout-timer">
        <Trans
          i18nKey="checkout.reservedFor"
          values={{ remaining: formatRemaining(remaining) }}
          components={{ strong: <strong /> }}
        />
      </p>
      <label className="checkout-card">
        {t("checkout.card")}
        <select value={card} onChange={(event) => setCard(event.target.value)}>
          {TEST_CARDS.map(({ token, label }) => (
            <option key={token} value={token}>
              {t(label)}
            </option>
          ))}
        </select>
      </label>
      <ActionButton disabled={disabled} onClick={() => onPlaceOrder(card)}>
        {t("checkout.placeOrder")}
      </ActionButton>
      <ActionButton disabled={disabled} onClick={onCancel}>
        {t("checkout.cancel")}
      </ActionButton>
    </div>
  );
}

function CartItems({
  items,
  availability,
  canUpdate,
  onIncrease,
  onDecrease,
  onRemove,
  onAcknowledge,
}: {
  items: CartItem[];
  availability: Map<string, number>;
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
    return <p ref={emptyRef} tabIndex={-1}>{t("cart.empty")}</p>;
  }

  // The server keeps items in the order they were added, so this shows the last added first.
  // updatedAt isn't used because rows would jump to the top whenever a quantity changed.
  const newestFirst = [...items].reverse();

  return (
    <ul ref={listRef} className="cart-items">
      {newestFirst.map((item, index) => (
        <li key={item.productId} className="cart-item">
          <div className="cart-item-details">
            <h3 id={`item-${item.productId}`} className="cart-item-name" tabIndex={-1}>
              {item.name}
            </h3>
            <div className="cart-item-meta">{item.sku}</div>
            <div className="cart-item-meta">{item.description}</div>
            <div className="cart-item-meta">
              {t("cart.unitPrice", { price: formatMoney(item.unitPrice) })}
            </div>
            <div className="cart-item-meta">
              {t("cart.updated", { date: new Date(item.updatedAt).toLocaleString(i18n.language) })}
            </div>
            {item.changes.length > 0 && (
              <div className="cart-item-changes">
                <p id={`changes-${item.productId}`}>{t("cart.changes.title")}</p>
                <ul aria-labelledby={`changes-${item.productId}`}>
                  {item.changes.map((change) => (
                    <li key={change.type}>{describeChange(change)}</li>
                  ))}
                </ul>
                <ActionButton
                  className="cart-item-acknowledge"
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
          <div className="cart-item-controls">
            <strong>{formatMoney(item.lineTotal)}</strong>
            <span className="quantity">
              <ActionButton
                // The server rejects a quantity of 0, so the remove button handles the last one
                disabled={!canUpdate || item.quantity <= 1}
                aria-label={t("cart.decreaseQuantity", { name: item.name })}
                onClick={() => onDecrease(item)}
              >
                −
              </ActionButton>
              {item.quantity}
              <ActionButton
                // The server would reject more than is available, and it still decides
                disabled={!canUpdate || item.quantity >= (availability.get(item.productId) ?? Infinity)}
                aria-label={t("cart.increaseQuantity", { name: item.name })}
                onClick={() => onIncrease(item)}
              >
                +
              </ActionButton>
            </span>
            <ActionButton
              data-remove
              className="cart-item-remove"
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
