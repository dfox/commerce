import { useEffect, useState } from "react";
import { useTranslation } from "react-i18next";
import { ActionButton } from "./ActionButton";
import { httpError } from "./apiError";
import { addCartItem, fetchCart, type Cart } from "./cart";
import { ErrorBands, useErrorBands } from "./ErrorBands";
import i18n, { apiFetch } from "./i18n";
import { formatMoney } from "./money";
import type { Photo } from "./photo";
import type { ProductDetails } from "./products";
import { ShopHeader } from "./ShopHeader";

type ProductState =
  | { status: "loading" }
  | { status: "error"; message: string }
  | { status: "notFound" }
  | { status: "loaded"; product: ProductDetails };

type CartState = { status: "loading" } | { status: "error" } | { status: "loaded"; cart: Cart };

/** The product, or null if there's none with that ID, which a link can still name */
async function fetchProductDetails(id: string, signal?: AbortSignal): Promise<ProductDetails | null> {
  const response = await apiFetch(`/products/${encodeURIComponent(id)}`, { signal });
  if (response.status === 404 || response.status === 400) {
    return null;
  }
  if (!response.ok) {
    throw httpError(i18n.t("errors.loadProduct"), response);
  }
  return response.json();
}

/**
 * A product's own page, at `product.html?id=…`: its photos, price, what's left, description and
 * attributes, with a quantity to add to the cart. As on the home page, an action reloads the
 * product and the cart whether or not it worked, and the server decides what can be added.
 */
export function ProductPage() {
  const { t } = useTranslation();
  const id = new URLSearchParams(window.location.search).get("id") ?? "";
  const [state, setState] = useState<ProductState>({ status: "loading" });
  const [cart, setCart] = useState<CartState>({ status: "loading" });
  const [quantity, setQuantity] = useState("1");
  const [updating, setUpdating] = useState(false);
  const [notice, setNotice] = useState<string | null>(null);
  const { errors, showError, dismissError } = useErrorBands();

  useEffect(() => {
    document.title = state.status === "loaded" ? state.product.name : t("pageTitle");
  }, [state, t]);

  useEffect(() => {
    const controller = new AbortController();

    fetchProductDetails(id, controller.signal)
      .then((product) => setState(product === null ? { status: "notFound" } : { status: "loaded", product }))
      .catch((error: Error) => {
        if (!controller.signal.aborted) {
          setState({ status: "error", message: error.message });
        }
      });
    fetchCart(controller.signal)
      .then((loaded) => setCart({ status: "loaded", cart: loaded }))
      .catch((error: Error) => {
        if (!controller.signal.aborted) {
          setCart({ status: "error" });
          showError(error.message);
        }
      });

    return () => controller.abort();
  }, [id, i18n.language]);

  async function add(product: ProductDetails, cartId: string) {
    setUpdating(true);
    setNotice(null);
    try {
      const count = Number(quantity);
      if (!Number.isInteger(count)) {
        throw new Error(i18n.t("errors.invalidQuantity", { quantity }));
      }
      await addCartItem(cartId, product.id, count);
      setNotice(t("productPage.added", { count, name: product.name }));
      setQuantity("1");
    } catch (error) {
      showError((error as Error).message);
    }
    // Whether or not it worked, since a failure usually means that the page was out of date
    try {
      const [reloaded, reloadedCart] = await Promise.all([fetchProductDetails(product.id), fetchCart()]);
      setState(reloaded === null ? { status: "notFound" } : { status: "loaded", product: reloaded });
      setCart({ status: "loaded", cart: reloadedCart });
    } catch (error) {
      showError((error as Error).message);
    } finally {
      setUpdating(false);
    }
  }

  const inCart =
    state.status === "loaded" && cart.status === "loaded"
      ? (cart.cart.items.find((item) => item.productId === state.product.id)?.quantity ?? 0)
      : 0;

  return (
    <>
      <ErrorBands errors={errors} onDismiss={dismissError} />
      <ShopHeader
        cartCount={cart.status === "loaded" ? cart.cart.items.reduce((count, item) => count + item.quantity, 0) : null}
      />
      <main className="mx-auto block h-auto max-w-7xl px-4 py-8 sm:px-6">
        <nav aria-label={t("productPage.breadcrumb")} className="mb-8 text-xs font-medium uppercase tracking-widest text-muted">
          <a href="/" className="text-muted no-underline hover:text-accent">{t("productPage.shop")}</a>
          {state.status === "loaded" && (
            <>
              <span aria-hidden="true"> / </span>
              <span aria-current="page">{state.product.name}</span>
            </>
          )}
        </nav>
        {state.status === "loading" && <p>{t("loading")}</p>}
        {state.status === "error" && <p>{state.message}</p>}
        {state.status === "notFound" && (
          <>
            <h1 className="text-3xl font-semibold">{t("productPage.notFound")}</h1>
            <p>
              <a href="/" className="text-ink">{t("productPage.backToShop")}</a>
            </p>
          </>
        )}
        {state.status === "loaded" && (
          <div className="grid grid-cols-1 gap-10 md:grid-cols-2 md:gap-16">
            <ProductPhotos name={state.product.name} photos={state.product.photos} />
            <div className="flex flex-col gap-6">
              <h1 className="m-0 text-3xl font-semibold leading-tight md:text-5xl">{state.product.name}</h1>
              <p className="m-0 text-2xl">{formatMoney(state.product.price)}</p>
              <p className="m-0 max-w-prose text-muted">{state.product.description}</p>
              <p className="m-0 text-sm text-muted">
                {state.product.available === 0
                  ? t("products.outOfStock")
                  : t("products.inStock", { count: state.product.available })}
                {inCart > 0 && ` · ${t("products.countInCart", { count: inCart })}`}
              </p>
              {state.product.available > 0 && (
                <div className="flex flex-wrap items-end gap-4 border-x-0 border-y border-solid border-line py-6">
                  <label className="flex flex-col gap-2 text-xs font-medium uppercase tracking-widest text-muted">
                    {t("productPage.quantity")}
                    <input
                      type="number"
                      min={1}
                      max={state.product.available}
                      step={1}
                      value={quantity}
                      className="w-20 border border-solid border-line bg-transparent px-3 py-3 font-sans text-base text-ink"
                      onChange={(event) => setQuantity(event.target.value)}
                    />
                  </label>
                  <ActionButton
                    variant="primary"
                    // The server would reject more than is available, and it still decides
                    disabled={updating || cart.status !== "loaded" || inCart >= state.product.available}
                    onClick={() => {
                      if (cart.status === "loaded" && state.status === "loaded") {
                        void add(state.product, cart.cart.id);
                      }
                    }}
                  >
                    {t("products.addToCart")}
                  </ActionButton>
                </div>
              )}
              <p role="status" className="m-0 min-h-6">
                {notice && (
                  <>
                    {notice} <a href="/#cart" className="text-ink">{t("productPage.viewCart")}</a>
                  </>
                )}
              </p>
              <dl className="m-0 grid grid-cols-[auto_1fr] gap-x-8 gap-y-3 text-sm">
                <dt className="text-muted">{t("products.sku")}</dt>
                <dd className="m-0">{state.product.sku}</dd>
                {state.product.attributes.map((attribute) => (
                  <div key={attribute.attributeId} className="contents">
                    <dt className="text-muted">{attribute.name}</dt>
                    <dd className="m-0">{attribute.values.join(", ")}</dd>
                  </div>
                ))}
              </dl>
            </div>
          </div>
        )}
      </main>
    </>
  );
}

/**
 * Every photo of the product, one large, with a button for each that shows it. With none, it's
 * an empty frame, which a screen reader passes over.
 */
function ProductPhotos({ name, photos }: { name: string; photos: Photo[] }) {
  const { t } = useTranslation();
  const [index, setIndex] = useState(0);

  if (photos.length === 0) {
    return <span className="block aspect-square w-full bg-surface" aria-hidden="true" />;
  }
  // The product is read again after an action, so it can have fewer than when this was chosen
  const shown = Math.min(index, photos.length - 1);
  const count = photos.length;

  return (
    <div className="flex flex-col gap-4">
      <img
        className="aspect-square w-full bg-surface object-cover"
        src={photos[shown].url}
        alt={t("products.photoOf", { name: photos[shown].alt, number: shown + 1, count })}
      />
      {count > 1 && (
        <ul className="m-0 grid list-none grid-cols-5 gap-3 p-0">
          {photos.map((photo, photoIndex) => (
            <li key={photo.id}>
              <button
                type="button"
                className={`block w-full cursor-pointer border border-solid bg-transparent p-0 ${photoIndex === shown ? "border-ink" : "border-transparent"}`}
                aria-label={t("products.showPhoto", { number: photoIndex + 1 })}
                aria-current={photoIndex === shown ? "true" : undefined}
                onClick={() => setIndex(photoIndex)}
              >
                <img className="block aspect-square w-full object-cover" src={photo.url} alt="" />
              </button>
            </li>
          ))}
        </ul>
      )}
    </div>
  );
}
