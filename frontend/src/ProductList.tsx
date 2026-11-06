import { useEffect, useState } from "react";
import { ActionButton } from "./ActionButton";

type Product = {
  id: string;
  sku: string;
  name: string;
  description: string;
  available: number;
};

type ProductsState =
  | { status: "loading" }
  | { status: "error"; message: string }
  | { status: "loaded"; products: Product[] };

async function fetchProducts(signal: AbortSignal): Promise<Product[]> {
  const response = await fetch("/products", { signal });
  if (!response.ok) {
    throw new Error(`Could not load the products (HTTP ${response.status})`);
  }
  return response.json();
}

// Changing the version reloads the products, because their availability may have changed
export function ProductList({
  version,
  canAdd,
  onAdd,
}: {
  version: number;
  canAdd: boolean;
  onAdd: (productId: string) => void;
}) {
  const [state, setState] = useState<ProductsState>({ status: "loading" });

  useEffect(() => {
    const controller = new AbortController();

    fetchProducts(controller.signal)
      .then((products) => setState({ status: "loaded", products }))
      .catch((error: Error) => {
        if (!controller.signal.aborted) {
          setState({ status: "error", message: error.message });
        }
      });

    return () => controller.abort();
  }, [version]);

  return (
    <section>
      <h2>Products</h2>
      {state.status === "loading" && <p>Loading…</p>}
      {state.status === "error" && <p role="alert">{state.message}</p>}
      {state.status === "loaded" && state.products.length === 0 && (
        <p>No products available.</p>
      )}
      {state.status === "loaded" && state.products.length > 0 && (
        <div className="scrollable">
          <table>
            <thead>
              <tr>
                <th scope="col">Sku</th>
                <th scope="col">Name</th>
                <th scope="col">Description</th>
                <th scope="col" className="number">Available</th>
                <th scope="col"><span className="visually-hidden">Actions</span></th>
              </tr>
            </thead>
            <tbody>
              {state.products.map((product) => (
                <tr key={product.id}>
                  <td>{product.sku}</td>
                  <td>{product.name}</td>
                  <td>{product.description}</td>
                  <td className="number">{product.available}</td>
                  <td className="number">
                    {product.available === 0 ? (
                      <ActionButton disabled aria-label={`${product.name} is out of stock`}>
                        Out of stock
                      </ActionButton>
                    ) : (
                      <ActionButton
                        disabled={!canAdd}
                        aria-label={`Add ${product.name} to cart`}
                        onClick={() => onAdd(product.id)}
                      >
                        Add to cart
                      </ActionButton>
                    )}
                  </td>
                </tr>
              ))}
            </tbody>
          </table>
        </div>
      )}
    </section>
  );
}
