import { useEffect, useState } from "react";
import { useTranslation } from "react-i18next";
import { addCartItem } from "../sales/cart/cartApi";
import { ErrorBands, useErrorBands } from "../ui/ErrorBands";
import { FeaturedCarousel } from "../catalog/showcase/FeaturedCarousel";
import { CART_PAGE } from "../sales/cart/MiniCart";
import { ProductList, useProducts } from "../catalog/product/ProductList";
import { HOME_SHOWCASE } from "../catalog/showcase/showcase";
import { ShopHeader } from "./ShopHeader";
import { useShopperCart } from "../sales/cart/useShopperCart";
import { useAdded } from "../sales/cart/useAdded";
import { useShowcase } from "../catalog/showcase/useShowcase";
import type { Picked } from "../catalog/search/types";
import { startCheckout } from "../sales/checkout/checkoutApi";

export function App() {
  const { t } = useTranslation();
  const { errors, showError, dismissError } = useErrorBands();
  const shopper = useShopperCart(showError);
  const { state, checkout } = shopper;
  const [updating, setUpdating] = useState(false);
  const [productsVersion, setProductsVersion] = useState(0);
  // A search from another page's header opens this one with what it asked for
  const [initialQuery] = useState(() => new URLSearchParams(window.location.search).get("q") ?? "");
  const [query, setQuery] = useState(initialQuery);
  const [picked, setPicked] = useState<Picked>([]);
  const products = useProducts(productsVersion, query, picked, showError);
  const showcase = useShowcase(HOME_SHOWCASE);
  const { added, recentlyAdded, markAdded } = useAdded();

  useEffect(() => {
    document.title = t("pageTitle");
  }, [t]);

  // Reloads whether or not the action worked, because a failure usually means that the page
  // was out of date. For example, stock may have run out. Says whether the action worked and the
  // page was brought up to date after it.
  async function runAction(action: () => Promise<void>): Promise<boolean> {
    setUpdating(true);
    let worked = true;

    try {
      await action();
    } catch (error) {
      worked = false;
      showError((error as Error).message);
    }

    try {
      await shopper.reload();
      setProductsVersion((version) => version + 1);
      // What's available of the featured products may have changed too
      await showcase.reload();
    } catch (error) {
      worked = false;
      showError((error as Error).message);
    } finally {
      setUpdating(false);
    }
    return worked;
  }

  // The cart's controls are only enabled once it has loaded, so there's always a cart to change
  async function runCartAction(action: (cartId: string) => Promise<void>): Promise<boolean> {
    if (state.status !== "loaded") {
      return false;
    }
    const id = state.cart.id;
    return runAction(() => action(id));
  }

  /** Adds one of the product, and shows that it was added once the cart has it */
  async function add(productId: string) {
    if (await runCartAction((id) => addCartItem(id, productId))) {
      markAdded(productId);
    }
  }

  // A cart can't change while it's being checked out, which the server also refuses
  const canUpdate = state.status === "loaded" && !updating && checkout === null;
  const cartQuantities = new Map(
    state.status === "loaded"
      ? state.cart.items.map((item): [string, number] => [item.productId, item.quantity])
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
        cart={state}
        checkout={checkout}
        canCheckout={canUpdate}
        // The checkout's timer and payment are on the cart's page, which it opens once it starts
        added={added}
        onCheckout={() =>
          void runCartAction(async (id) => {
            await startCheckout(id);
            window.location.assign(CART_PAGE);
          })
        }
      />
      {/* The page scrolls, as a shop's does */}
      <main className="mx-auto block h-auto max-w-7xl px-4 py-8 sm:px-6">
        {home && (
          <FeaturedCarousel
            state={showcase.state}
            cartQuantities={cartQuantities}
            canAdd={canUpdate}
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
          canAdd={canUpdate}
          recentlyAdded={recentlyAdded}
          onAdd={(productId) => void add(productId)}
        />
      </main>
    </>
  );
}
