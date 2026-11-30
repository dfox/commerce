import { useState } from "react";
import { useTranslation } from "react-i18next";
import { ActionButton } from "../../ui/ActionButton";
import { formatMoney } from "../../money";
import { productPath } from "../product/product";
import { addLabel } from "../product/ProductList";
import type { ShowcaseState } from "./useShowcase";
import type { Product } from "../product/types";

/**
 * The home page's featured products, one at a time, the first one first. It only moves when the
 * shopper asks, with Previous and Next, since one that moves by itself is hard to read and to use
 * with a keyboard, and which one is showing is announced. Until the showcase loads, or if it
 * can't, or holds nothing, there's nothing to show.
 */
export function FeaturedCarousel({
  state,
  cartQuantities,
  canAdd,
  recentlyAdded,
  onAdd,
}: {
  state: ShowcaseState;
  cartQuantities: Map<string, number>;
  canAdd: boolean;
  // The product added a moment ago, whose button says so
  recentlyAdded: string | null;
  onAdd: (productId: string) => void;
}) {
  const { t } = useTranslation();
  const [index, setIndex] = useState(0);

  if (state.status !== "loaded" || state.showcase.products.length === 0) {
    return null;
  }
  const { products } = state.showcase;
  // The showcase is read again after each action, so it can have fewer than when this was chosen
  const shown = Math.min(index, products.length - 1);
  const product = products[shown];
  const number = shown + 1;
  const count = products.length;

  return (
    <section
      aria-roledescription={t("featured.carousel")}
      aria-label={t("featured.title")}
      className="mb-16 grid grid-cols-1 overflow-hidden bg-surface md:grid-cols-2"
    >
      <div role="group" aria-roledescription={t("featured.slide")} aria-label={t("featured.position", { number, count })} className="contents">
        <FeaturedPhoto product={product} />
        <div className="flex flex-col justify-center gap-5 p-8 md:p-14">
          <p className="m-0 text-xs font-medium uppercase tracking-widest text-accent">{t("featured.title")}</p>
          <h2 className="m-0 text-3xl font-semibold leading-tight md:text-5xl">
            <a href={productPath(product.id)} className="text-ink no-underline hover:text-accent">{product.name}</a>
          </h2>
          <p className="m-0 max-w-prose text-muted">{product.description}</p>
          <p className="m-0 text-2xl">{formatMoney(product.price)}</p>
          <div>
            {product.available === 0 ? (
              <ActionButton variant="primary" disabled aria-label={t("products.itemOutOfStock", { name: product.name })}>
                {t("products.outOfStock")}
              </ActionButton>
            ) : (
              <ActionButton
                variant="primary"
                // The server would reject more than is available, and it still decides
                disabled={!canAdd || (cartQuantities.get(product.id) ?? 0) >= product.available}
                aria-label={addLabel(product.name, recentlyAdded === product.id)}
                onClick={() => onAdd(product.id)}
              >
                {recentlyAdded === product.id ? t("products.added") : t("products.addToCart")}
              </ActionButton>
            )}
          </div>
        </div>
      </div>
      {count > 1 && (
        <div className="flex items-center gap-6 border-t border-line px-8 py-4 md:col-start-2 md:px-14">
          <ActionButton variant="quiet" disabled={shown === 0} onClick={() => setIndex(shown - 1)}>
            {t("featured.previous")}
          </ActionButton>
          <p role="status" className="m-0 text-sm text-muted">{t("featured.position", { number, count })}</p>
          <ActionButton variant="quiet" disabled={shown === count - 1} onClick={() => setIndex(shown + 1)}>
            {t("featured.next")}
          </ActionButton>
        </div>
      )}
    </section>
  );
}

function FeaturedPhoto({ product }: { product: Product }) {
  const photo = product.photos[0];

  // The name's link says where it goes, so this one is left out of the tab order and reading order
  return (
    <a href={productPath(product.id)} tabIndex={-1} aria-hidden="true" className="block md:row-span-2">
      {photo ? (
        <img className="block aspect-square h-full w-full object-cover" src={photo.url} alt="" />
      ) : (
        <span className="block aspect-square w-full" />
      )}
    </a>
  );
}
