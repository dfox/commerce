import { useEffect, useRef, useState } from "react";
import { Trans, useTranslation } from "react-i18next";
import { ActionButton } from "./ActionButton";
import { httpError, responseError } from "./apiError";
import { ErrorBands, useErrorBands } from "./ErrorBands";
import i18n, { apiFetch } from "./i18n";
import { formatMoney, type Money } from "./money";
import { FeaturedCarousel } from "./FeaturedCarousel";
import { HOME_SHOWCASE } from "./showcase";
import { ShopHeader } from "./ShopHeader";
import { useShowcase } from "./useShowcase";
import { describeChange, type ProductChange } from "./productChange";
import type { Photo } from "./photo";
import { PhotoGallery } from "./PhotoGallery";
import { ProductList, useProducts } from "./ProductList";
import type { Picked } from "./facets";
import { useCollapsed } from "./useCollapsed";

const CART_ID_KEY = "cartId";
const CART_COLLAPSED_KEY = "cartCollapsed";

// The shopper's cart, kept in memory as well, since storage can be unavailable, for example in a
// private window. Then the cart lasts only as long as the page.
let shopperCartId: string | null = savedCartId();

function savedCartId(): string | null {
  try {
    return localStorage.getItem(CART_ID_KEY);
  } catch {
    return null;
  }
}

function saveCartId(id: string) {
  shopperCartId = id;
  try {
    localStorage.setItem(CART_ID_KEY, id);
  } catch {
    // The cart just won't outlast this page
  }
}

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
  photos: Photo[];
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

/**
 * The shopper's cart. A shopper who has none yet, or whose cart is gone because it was left long
 * enough to expire, gets a new one.
 */
async function fetchCart(signal?: AbortSignal): Promise<Cart> {
  if (shopperCartId !== null) {
    const response = await apiFetch(`/cart/${shopperCartId}`, { signal });
    if (response.ok) {
      return response.json();
    }
    if (response.status !== 404) {
      throw await responseError(response, i18n.t("errors.loadCart"));
    }
  }
  const cart = await createCart(signal);
  saveCartId(cart.id);
  return cart;
}

async function createCart(signal?: AbortSignal): Promise<Cart> {
  const response = await apiFetch("/carts", { method: "POST", signal });
  if (!response.ok) {
    throw await responseError(response, i18n.t("errors.createCart"));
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
  if (response.status === 204) {
    return null;
  }
  if (!response.ok) {
    throw httpError(i18n.t("errors.loadCheckout"), response);
  }
  return response.json();
}

/** The checkout is found from the cart, which may be a new one, so the cart comes first */
async function fetchCartAndCheckout(signal?: AbortSignal): Promise<[Cart, Checkout | null]> {
  const cart = await fetchCart(signal);
  return [cart, await fetchCheckout(cart.id, signal)];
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
  const [query, setQuery] = useState("");
  const [picked, setPicked] = useState<Picked>([]);
  const products = useProducts(productsVersion, query, picked, showError);
  const [cartCollapsed, setCartCollapsed] = useCollapsed(CART_COLLAPSED_KEY);
  const showcase = useShowcase(HOME_SHOWCASE);
  const cartHeadingRef = useRef<HTMLHeadingElement>(null);

  useEffect(() => {
    document.title = t("pageTitle");
  }, [t]);

  useEffect(() => {
    const controller = new AbortController();

    fetchCartAndCheckout(controller.signal)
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
    const [cart, checkout] = await fetchCartAndCheckout();
    setState({ status: "loaded", cart });
    setCheckout(checkout);
    setProductsVersion((version) => version + 1);
    // What's available of the featured products may have changed too
    await showcase.reload();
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
      if ((await reload()) === null) {
        setNotice(t("checkout.expired"));
      }
    } catch (error) {
      showError((error as Error).message);
    }
  }

  const canUpdate = state.status === "loaded" && !updating && checkout === null;
  // The checkout's timer and payment are in the cart, so it's open while there is one
  const cartOpen = !cartCollapsed || checkout !== null;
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

  // The carousel is the home page's, so it makes way for a search or picked values
  const home = query.trim() === "" && picked.length === 0;

  return (
    <>
      <ErrorBands errors={errors} onDismiss={dismissError} />
      <ShopHeader
        onSearch={setQuery}
        cartCount={state.status === "loaded" ? state.cart.items.reduce((count, item) => count + item.quantity, 0) : null}
        onOpenCart={() => {
          setCartCollapsed(false);
          cartHeadingRef.current?.focus();
        }}
      />
      {/* The page scrolls, as a shop's does, rather than each column on its own */}
      <main className="mx-auto block h-auto max-w-7xl px-4 py-8 sm:px-6">
        {notice && <p role="status">{notice}</p>}
        {home && (
          <FeaturedCarousel
            state={showcase.state}
            cartQuantities={cartQuantities}
            canAdd={canUpdate}
            onAdd={(productId) => runCartAction((id) => addCartItem(id, productId))}
          />
        )}
        <div className={cartOpen ? "columns" : "columns cart-collapsed"}>
          <ProductList
            list={products}
            query={query}
            picked={picked}
            onPick={setPicked}
            onError={showError}
            cartQuantities={cartQuantities}
            canAdd={canUpdate}
            onAdd={(productId) => runCartAction((id) => addCartItem(id, productId))}
          />
          <section id="cart" className="cart">
            <div className="section-header">
              <h2 ref={cartHeadingRef} tabIndex={-1}>{t("cart.title")}</h2>
              {checkout === null && (
                <ActionButton aria-expanded={cartOpen} onClick={() => setCartCollapsed(cartOpen)}>
                  {cartOpen ? t("cart.hide") : t("cart.show")}
                </ActionButton>
              )}
            </div>
            {!cartOpen && state.status === "loaded" && (
              <CartSummary
                cart={state.cart}
                canCheckout={canUpdate}
                onCheckout={() => runCartAction(startCheckout)}
              />
            )}
            {cartOpen && (
              <>
                {state.status === "loading" && <p>{t("loading")}</p>}
                {state.status === "error" && <p>{state.message}</p>}
                {state.status === "loaded" && (
                  <div className="scrollable">
                    <CartItems
                      items={withCheckoutPrices(state.cart.items, checkout)}
                      availability={availability}
                      canUpdate={canUpdate}
                      onIncrease={(item) => runCartAction((id) => addCartItem(id, item.productId))}
                      onDecrease={(item) =>
                        runCartAction((id) => setCartItemQuantity(id, item.productId, item.quantity - 1))
                      }
                      onRemove={(item) => runCartAction((id) => removeCartItem(id, item.productId))}
                      onAcknowledge={(item) => runCartAction((id) => acknowledgeCartItemChanges(id, item))}
                    />
                  </div>
                )}
                {state.status === "loaded" && checkout === null && state.cart.items.length > 0 && (
                  <CheckoutStart
                    total={state.cart.total}
                    disabled={!canUpdate}
                    onStart={() => runCartAction(startCheckout)}
                  />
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
              </>
            )}
          </section>
        </div>
      </main>
    </>
  );
}

function formatRemaining(milliseconds: number): string {
  const seconds = Math.ceil(Math.max(milliseconds, 0) / 1000);
  return `${Math.floor(seconds / 60)}:${String(seconds % 60).padStart(2, "0")}`;
}

/**
 * What a closed cart shows: each item's name, quantity and line total, then the cart's total and
 * the button that starts a checkout, as the open cart has. The total sits under the items, and
 * stays in view at the bottom once there are more than fit.
 */
function CartSummary({
  cart,
  canCheckout,
  onCheckout,
}: {
  cart: Cart;
  canCheckout: boolean;
  onCheckout: () => void;
}) {
  const { t } = useTranslation();

  if (cart.items.length === 0) {
    return (
      <div className="cart-summary">
        <p>{t("cart.empty")}</p>
      </div>
    );
  }

  return (
    <div className="cart-summary">
      <div className="scrollable">
        <ul className="cart-summary-items">
          {cart.items.map((item) => (
            <li key={item.productId}>
              <span className="cart-summary-name">{item.name}</span>
              <span>{t("cart.summaryQuantity", { quantity: item.quantity })}</span>
              <span className="number">{formatMoney(item.lineTotal)}</span>
            </li>
          ))}
        </ul>
        {cart.items.some((item) => item.changes.length > 0) && <p>{t("cart.summaryChanges")}</p>}
      </div>
      <CheckoutStart total={cart.total} disabled={!canCheckout} onStart={onCheckout} live />
    </div>
  );
}

/**
 * The cart's total and the button that starts a checkout. A `live` total is announced when it
 * changes, for a closed cart, where adding an item shows nowhere else.
 */
function CheckoutStart({
  total,
  disabled,
  onStart,
  live = false,
}: {
  total: Money;
  disabled: boolean;
  onStart: () => void;
  live?: boolean;
}) {
  const { t } = useTranslation();

  return (
    <div className="checkout">
      <CheckoutTotal total={total} live={live} />
      <ActionButton disabled={disabled} onClick={onStart}>
        {t("checkout.start")}
      </ActionButton>
    </div>
  );
}

function CheckoutTotal({ total, live = false }: { total: Money; live?: boolean }) {
  return (
    <p className="checkout-total" role={live ? "status" : undefined}>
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
          <PhotoGallery name={item.name} photos={item.photos} />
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
