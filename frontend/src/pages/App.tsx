import { useEffect, useState } from "react";
import { useTranslation } from "react-i18next";
import { ErrorBands, useErrorBands } from "../ui/ErrorBands";
import { FeaturedCarousel } from "../catalog/showcase/FeaturedCarousel";
import { CART_PAGE } from "../sales/cart/cartPage";
import { ProductList } from "../catalog/product/ProductList";
import { useProducts } from "../catalog/product/useProducts";
import { HOME_SHOWCASE } from "../catalog/showcase/showcase";
import { ShopHeader } from "./ShopHeader";
import { useShopperCart } from "../sales/cart/useShopperCart";
import { useAdded } from "../sales/cart/useAdded";
import { useShowcase } from "../catalog/showcase/useShowcase";
import type { Picked } from "../catalog/search/types";

export function App() {
  const { t } = useTranslation();
  const { errors, showError, dismissError } = useErrorBands();
  const [productsVersion, setProductsVersion] = useState(0);
  // A search from another page's header opens this one with what it asked for
  const [initialQuery] = useState(() => new URLSearchParams(window.location.search).get("q") ?? "");
  const [query, setQuery] = useState(initialQuery);
  const [picked, setPicked] = useState<Picked>([]);
  const products = useProducts(productsVersion, query, picked, showError);
  const showcase = useShowcase(HOME_SHOWCASE);
  // What's available of the products, and of the featured ones, may have changed with the cart
  const shopper = useShopperCart(showError, async () => {
    setProductsVersion((version) => version + 1);
    await showcase.reload();
  });
  const { cart, checkout, canChange } = shopper;
  const { added, recentlyAdded, markAdded } = useAdded();

  useEffect(() => {
    document.title = t("pageTitle");
  }, [t]);

  /** Adds one of the product, and shows that it was added once the cart has it */
  async function add(productId: string) {
    if (await shopper.addItem(productId)) {
      markAdded(productId);
    }
  }

  // The checkout's timer and payment are on the cart's page, which it opens once it starts
  async function checkOut() {
    if (await shopper.startCheckout()) {
      window.location.assign(CART_PAGE);
    }
  }

  const cartQuantities = new Map(
    cart.status === "loaded"
      ? cart.cart.items.map((item): [string, number] => [item.productId, item.quantity])
      : [],
  );

  // The carousel is the home page's, so it makes way for a search or picked values
  const home = query.trim() === "" && picked.length === 0;

  return (
    <>
      <ErrorBands errors={errors} onDismiss={dismissError} />
      <ShopHeader
        onSearch={setQuery}
        initialQuery={initialQuery}
        cart={cart}
        checkout={checkout}
        canCheckout={canChange}
        added={added}
        onCheckout={() => void checkOut()}
      />
      {/* The page scrolls, as a shop's does */}
      <main className="mx-auto block h-auto max-w-7xl px-4 py-8 sm:px-6">
        {home && (
          <FeaturedCarousel
            state={showcase.state}
            cartQuantities={cartQuantities}
            canAdd={canChange}
            recentlyAdded={recentlyAdded}
            onAdd={(productId) => void add(productId)}
          />
        )}
        <ProductList
          list={products}
          query={query}
          picked={picked}
          onPick={setPicked}
          onError={showError}
          cartQuantities={cartQuantities}
          canAdd={canChange}
          recentlyAdded={recentlyAdded}
          onAdd={(productId) => void add(productId)}
        />
      </main>
    </>
  );
}
