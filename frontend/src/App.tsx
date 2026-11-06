import { useEffect, useRef, useState } from "react";
import { ActionButton } from "./ActionButton";
import { EventLog } from "./EventLog";
import { ProductList } from "./ProductList";

// The cart seeded by Dependencies.kt on the server
const CART_ID = "9044d7c4-7bea-4370-b9a5-cb6461b67ca2";

type CartItem = {
  productId: string;
  sku: string;
  name: string;
  description: string;
  quantity: number;
  updatedAt: string;
};

type Cart = {
  id: string;
  items: CartItem[];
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
};

// The server explains most failures in the response body, and the fallback covers the rest
async function responseError(response: Response, fallback: string): Promise<Error> {
  const message = await response.text();
  return new Error(message || `${fallback} (HTTP ${response.status})`);
}

async function fetchCart(id: string, signal?: AbortSignal): Promise<Cart> {
  const response = await fetch(`/cart/${id}`, { signal });
  if (!response.ok) {
    throw new Error(`Could not load the cart (HTTP ${response.status})`);
  }
  return response.json();
}

async function addCartItem(id: string, productId: string): Promise<void> {
  const response = await fetch(`/cart/${id}/items`, {
    method: "POST",
    headers: { "Content-Type": "application/json" },
    body: JSON.stringify({ productId, quantity: 1 }),
  });
  if (!response.ok) {
    throw await responseError(response, "Could not add the product");
  }
}

async function setCartItemQuantity(
  id: string,
  productId: string,
  quantity: number,
): Promise<void> {
  const response = await fetch(`/cart/${id}/items/${productId}`, {
    method: "PATCH",
    headers: { "Content-Type": "application/json" },
    body: JSON.stringify({ quantity }),
  });
  if (!response.ok) {
    throw await responseError(response, "Could not update the quantity");
  }
}

async function removeCartItem(id: string, productId: string): Promise<void> {
  const response = await fetch(`/cart/${id}/items/${productId}`, {
    method: "DELETE",
  });
  if (!response.ok) {
    throw await responseError(response, "Could not remove the item");
  }
}

/** The cart's active checkout, or null if it doesn't have one */
async function fetchCheckout(cartId: string, signal?: AbortSignal): Promise<Checkout | null> {
  const response = await fetch(`/cart/${cartId}/checkout`, { signal });
  if (response.status === 404) {
    return null;
  }
  if (!response.ok) {
    throw new Error(`Could not load the checkout (HTTP ${response.status})`);
  }
  return response.json();
}

async function startCheckout(cartId: string): Promise<void> {
  const response = await fetch(`/cart/${cartId}/checkout`, { method: "POST" });
  if (!response.ok) {
    throw await responseError(response, "Could not start the checkout");
  }
}

async function completeCheckout(id: string): Promise<void> {
  const response = await fetch(`/checkout/${id}/complete`, { method: "POST" });
  if (!response.ok) {
    throw await responseError(response, "Could not place the order");
  }
}

async function cancelCheckout(id: string): Promise<void> {
  const response = await fetch(`/checkout/${id}/cancel`, { method: "POST" });
  if (!response.ok) {
    throw await responseError(response, "Could not cancel the checkout");
  }
}

export function App() {
  const [state, setState] = useState<CartState>({ status: "loading" });
  const [checkout, setCheckout] = useState<Checkout | null>(null);
  const [updating, setUpdating] = useState(false);
  const [updateError, setUpdateError] = useState<string | null>(null);
  const [notice, setNotice] = useState<string | null>(null);
  const [productsVersion, setProductsVersion] = useState(0);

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
        }
      });

    return () => controller.abort();
  }, []);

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
    setUpdateError(null);
    setNotice(null);

    let failed = false;
    try {
      await action();
    } catch (error) {
      failed = true;
      setUpdateError((error as Error).message);
    }

    try {
      await reload();
    } catch (error) {
      if (!failed) {
        setUpdateError((error as Error).message);
      }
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
        setNotice("Your checkout expired, so the items are no longer reserved.");
      }
    } catch (error) {
      setUpdateError((error as Error).message);
    }
  }

  const canUpdate = state.status === "loaded" && !updating && checkout === null;

  return (
    <main>
      <h1>Commerce</h1>
      <div className="columns">
        <ProductList
          version={productsVersion}
          canAdd={canUpdate}
          onAdd={(productId) => runAction(() => addCartItem(CART_ID, productId))}
        />
        <section>
          <h2>Your cart</h2>
          {state.status === "loading" && <p>Loading…</p>}
          {state.status === "error" && <p role="alert">{state.message}</p>}
          {state.status === "loaded" && (
            <div className="scrollable">
              <CartItems
                items={state.cart.items}
                canUpdate={canUpdate}
                onIncrease={(item) => runAction(() => addCartItem(CART_ID, item.productId))}
                onDecrease={(item) =>
                  runAction(() => setCartItemQuantity(CART_ID, item.productId, item.quantity - 1))
                }
                onRemove={(item) => runAction(() => removeCartItem(CART_ID, item.productId))}
              />
            </div>
          )}
          {state.status === "loaded" && checkout === null && state.cart.items.length > 0 && (
            <div className="checkout">
              <ActionButton
                disabled={!canUpdate}
                onClick={() => runAction(() => startCheckout(CART_ID))}
              >
                Checkout
              </ActionButton>
            </div>
          )}
          {checkout !== null && (
            <CheckoutPanel
              key={checkout.id}
              checkout={checkout}
              disabled={updating}
              onExpired={onExpired}
              onPlaceOrder={() =>
                runAction(async () => {
                  await completeCheckout(checkout.id);
                  setNotice("Thank you! Your order has been placed.");
                })
              }
              onCancel={() => runAction(() => cancelCheckout(checkout.id))}
            />
          )}
          {notice && <p role="status">{notice}</p>}
          {updateError && <p role="alert">{updateError}</p>}
        </section>
      </div>
      <EventLog />
    </main>
  );
}

function formatRemaining(milliseconds: number): string {
  const seconds = Math.ceil(Math.max(milliseconds, 0) / 1000);
  return `${Math.floor(seconds / 60)}:${String(seconds % 60).padStart(2, "0")}`;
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
  onPlaceOrder: () => void;
  onCancel: () => void;
}) {
  const [now, setNow] = useState(Date.now);

  useEffect(() => {
    const timer = setInterval(() => setNow(Date.now()), 1000);
    return () => clearInterval(timer);
  }, []);

  const remaining = Date.parse(checkout.expiresAt) - now;
  const expired = remaining <= 0;

  useEffect(() => {
    if (expired) {
      onExpired();
    }
  }, [expired]);

  return (
    <div className="checkout">
      <p className="checkout-timer">
        Your items are reserved for <strong>{formatRemaining(remaining)}</strong>
      </p>
      <ActionButton disabled={disabled} onClick={onPlaceOrder}>
        Place order
      </ActionButton>
      <ActionButton disabled={disabled} onClick={onCancel}>
        Cancel
      </ActionButton>
    </div>
  );
}

function CartItems({
  items,
  canUpdate,
  onIncrease,
  onDecrease,
  onRemove,
}: {
  items: CartItem[];
  canUpdate: boolean;
  onIncrease: (item: CartItem) => void;
  onDecrease: (item: CartItem) => void;
  onRemove: (item: CartItem) => void;
}) {
  const listRef = useRef<HTMLUListElement>(null);
  const emptyRef = useRef<HTMLParagraphElement>(null);
  const removing = useRef<{ productId: string; index: number } | null>(null);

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

  if (items.length === 0) {
    return <p ref={emptyRef} tabIndex={-1}>Your cart is empty.</p>;
  }

  // The server keeps items in the order they were added, so this shows the last added first.
  // updatedAt isn't used because rows would jump to the top whenever a quantity changed.
  const newestFirst = [...items].reverse();

  return (
    <ul ref={listRef} className="cart-items">
      {newestFirst.map((item, index) => (
        <li key={item.productId} className="cart-item">
          <div className="cart-item-details">
            <h3 className="cart-item-name">{item.name}</h3>
            <div className="cart-item-meta">{item.sku}</div>
            <div className="cart-item-meta">{item.description}</div>
            <div className="cart-item-meta">
              Updated {new Date(item.updatedAt).toLocaleString()}
            </div>
          </div>
          <div className="cart-item-controls">
            <span className="quantity">
              <ActionButton
                // The server rejects a quantity of 0, so the remove button handles the last one
                disabled={!canUpdate || item.quantity <= 1}
                aria-label={`Decrease quantity of ${item.name}`}
                onClick={() => onDecrease(item)}
              >
                −
              </ActionButton>
              {item.quantity}
              <ActionButton
                disabled={!canUpdate}
                aria-label={`Increase quantity of ${item.name}`}
                onClick={() => onIncrease(item)}
              >
                +
              </ActionButton>
            </span>
            <ActionButton
              data-remove
              className="cart-item-remove"
              disabled={!canUpdate}
              aria-label={`Remove ${item.name} from cart`}
              onClick={() => {
                removing.current = { productId: item.productId, index };
                onRemove(item);
              }}
            >
              Remove
            </ActionButton>
          </div>
        </li>
      ))}
    </ul>
  );
}
