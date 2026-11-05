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

async function fetchCart(id: string, signal: AbortSignal): Promise<Cart> {
  const response = await fetch(`/cart/${id}`, { signal });
  if (!response.ok) {
    throw new Error(`Could not load the cart (HTTP ${response.status})`);
  }
  return response.json();
}

async function addCartItem(id: string, productId: string): Promise<Cart> {
  const response = await fetch(`/cart/${id}/items`, {
    method: "POST",
    headers: { "Content-Type": "application/json" },
    body: JSON.stringify({ productId, quantity: 1 }),
  });
  if (!response.ok) {
    throw new Error(`Could not add the product (HTTP ${response.status})`);
  }
  return response.json();
}

async function setCartItemQuantity(
  id: string,
  productId: string,
  quantity: number,
): Promise<Cart> {
  const response = await fetch(`/cart/${id}/items/${productId}`, {
    method: "PATCH",
    headers: { "Content-Type": "application/json" },
    body: JSON.stringify({ quantity }),
  });
  if (!response.ok) {
    throw new Error(`Could not update the quantity (HTTP ${response.status})`);
  }
  return response.json();
}

async function removeCartItem(id: string, productId: string): Promise<Cart> {
  const response = await fetch(`/cart/${id}/items/${productId}`, {
    method: "DELETE",
  });
  if (!response.ok) {
    throw new Error(`Could not remove the item (HTTP ${response.status})`);
  }
  return response.json();
}

export function App() {
  const [state, setState] = useState<CartState>({ status: "loading" });
  const [updating, setUpdating] = useState(false);
  const [updateError, setUpdateError] = useState<string | null>(null);

  useEffect(() => {
    const controller = new AbortController();

    fetchCart(CART_ID, controller.signal)
      .then((cart) => setState({ status: "loaded", cart }))
      .catch((error: Error) => {
        if (!controller.signal.aborted) {
          setState({ status: "error", message: error.message });
        }
      });

    return () => controller.abort();
  }, []);

  function updateCart(update: Promise<Cart>) {
    setUpdating(true);
    setUpdateError(null);

    update
      .then((cart) => setState({ status: "loaded", cart }))
      .catch((error: Error) => setUpdateError(error.message))
      .finally(() => setUpdating(false));
  }

  const canUpdate = state.status === "loaded" && !updating;

  return (
    <main>
      <h1>Commerce</h1>
      <div className="columns">
        <ProductList
          canAdd={canUpdate}
          onAdd={(productId) => updateCart(addCartItem(CART_ID, productId))}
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
                onIncrease={(item) => updateCart(addCartItem(CART_ID, item.productId))}
                onDecrease={(item) =>
                  updateCart(setCartItemQuantity(CART_ID, item.productId, item.quantity - 1))
                }
                onRemove={(item) => updateCart(removeCartItem(CART_ID, item.productId))}
              />
            </div>
          )}
          {updateError && <p role="alert">{updateError}</p>}
        </section>
      </div>
      <EventLog />
    </main>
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
  const tableRef = useRef<HTMLTableElement>(null);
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

    const buttons = tableRef.current?.querySelectorAll<HTMLButtonElement>("[data-remove]");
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
    <table ref={tableRef}>
      <thead>
        <tr>
          <th scope="col" className="cart-detail">Sku</th>
          <th scope="col">Name</th>
          <th scope="col" className="cart-detail">Description</th>
          <th scope="col" className="number">Quantity</th>
          <th scope="col" className="cart-detail">Updated</th>
          <th scope="col"><span className="visually-hidden">Actions</span></th>
        </tr>
      </thead>
      <tbody>
        {newestFirst.map((item, index) => (
          <tr key={item.productId}>
            <td className="cart-detail">{item.sku}</td>
            <td>{item.name}</td>
            <td className="cart-detail">{item.description}</td>
            <td className="number">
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
            </td>
            <td className="cart-detail">{new Date(item.updatedAt).toLocaleString()}</td>
            <td className="number">
              <ActionButton
                data-remove
                disabled={!canUpdate}
                aria-label={`Remove ${item.name} from cart`}
                onClick={() => {
                  removing.current = { productId: item.productId, index };
                  onRemove(item);
                }}
              >
                Remove
              </ActionButton>
            </td>
          </tr>
        ))}
      </tbody>
    </table>
  );
}
