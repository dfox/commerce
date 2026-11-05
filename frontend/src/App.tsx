import { useEffect, useState } from "react";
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

export function App() {
  const [state, setState] = useState<CartState>({ status: "loading" });
  const [adding, setAdding] = useState(false);
  const [addError, setAddError] = useState<string | null>(null);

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

  function addToCart(productId: string) {
    setAdding(true);
    setAddError(null);

    addCartItem(CART_ID, productId)
      .then((cart) => setState({ status: "loaded", cart }))
      .catch((error: Error) => setAddError(error.message))
      .finally(() => setAdding(false));
  }

  return (
    <main>
      <h1>Your cart</h1>
      {state.status === "loading" && <p>Loading…</p>}
      {state.status === "error" && <p role="alert">{state.message}</p>}
      {state.status === "loaded" && <CartItems items={state.cart.items} />}
      {addError && <p role="alert">{addError}</p>}
      <ProductList canAdd={state.status === "loaded" && !adding} onAdd={addToCart} />
      <EventLog />
    </main>
  );
}

function CartItems({ items }: { items: CartItem[] }) {
  if (items.length === 0) {
    return <p>Your cart is empty.</p>;
  }

  return (
    <table>
      <thead>
        <tr>
          <th scope="col">Product</th>
          <th scope="col">Sku</th>
          <th scope="col">Name</th>
          <th scope="col">Description</th>
          <th scope="col" className="number">Quantity</th>
          <th scope="col">Updated</th>
        </tr>
      </thead>
      <tbody>
        {items.map((item) => (
          <tr key={item.productId}>
            <td><code>{item.productId}</code></td>
            <td>{item.sku}</td>
            <td>{item.name}</td>
            <td>{item.description}</td>
            <td className="number">{item.quantity}</td>
            <td>{new Date(item.updatedAt).toLocaleString()}</td>
          </tr>
        ))}
      </tbody>
    </table>
  );
}
