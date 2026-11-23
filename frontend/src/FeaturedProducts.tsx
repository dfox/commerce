import { useRef } from "react";
import { useTranslation } from "react-i18next";
import { ActionButton } from "./ActionButton";
import { formatMoney } from "./money";
import { moved } from "./moved";
import { ProductPhoto } from "./ProductPhoto";
import { featureProduct, reorderShowcase, unfeatureProduct, type Showcase } from "./showcase";
import type { ShowcaseState } from "./useShowcase";

/**
 * The home page's featured products, in the order the shop shows them, which can be moved and
 * removed. Each change is made from the version showing, so one made from an out of date list is
 * refused. A product is featured from its own panel.
 */
export function FeaturedProducts({
  state,
  disabled,
  run,
}: {
  state: ShowcaseState;
  disabled: boolean;
  run: (action: () => Promise<void>) => Promise<void>;
}) {
  const { t } = useTranslation();
  const headingRef = useRef<HTMLHeadingElement>(null);

  async function remove(showcase: Showcase, productId: string) {
    await run(() => unfeatureProduct(showcase, productId));
    // The button that was pressed has gone with its product
    headingRef.current?.focus();
  }

  function move(showcase: Showcase, index: number, by: number) {
    const ids = showcase.products.map((product) => product.id);
    void run(() => reorderShowcase(showcase, moved(ids, index, by)));
  }

  return (
    <>
      <h3 ref={headingRef} tabIndex={-1}>{t("admin.homePage")}</h3>
      <p>{t("admin.featuredIntro")}</p>
      {state.status === "loading" && <p>{t("loading")}</p>}
      {state.status === "error" && <p>{state.message}</p>}
      {state.status === "loaded" && state.showcase.products.length === 0 && <p>{t("admin.noFeatured")}</p>}
      {state.status === "loaded" && state.showcase.products.length > 0 && (
        <ol className="flex flex-col gap-3 p-0">
          {state.showcase.products.map((product, index) => (
            <li key={product.id} className="flex flex-wrap items-center gap-3">
              <ProductPhoto photo={product.photos[0]} />
              <span className="min-w-40 flex-1">
                {product.name} · {formatMoney(product.price)}
              </span>
              <div className="admin-actions">
                <ActionButton
                  disabled={disabled || index === 0}
                  aria-label={t("admin.moveFeaturedEarlier", { name: product.name })}
                  onClick={() => move(state.showcase, index, -1)}
                >
                  {t("admin.earlier")}
                </ActionButton>
                <ActionButton
                  disabled={disabled || index === state.showcase.products.length - 1}
                  aria-label={t("admin.moveFeaturedLater", { name: product.name })}
                  onClick={() => move(state.showcase, index, 1)}
                >
                  {t("admin.later")}
                </ActionButton>
                <ActionButton
                  disabled={disabled}
                  aria-label={t("admin.unfeature", { name: product.name })}
                  onClick={() => void remove(state.showcase, product.id)}
                >
                  {t("admin.remove")}
                </ActionButton>
              </div>
            </li>
          ))}
        </ol>
      )}
    </>
  );
}

/**
 * Whether `productId` is on the home page, with a button that features it or stops featuring it.
 * The button stays where it is when it changes, so focus stays on it.
 */
export function FeatureControls({
  productId,
  state,
  disabled,
  run,
}: {
  productId: string;
  state: ShowcaseState;
  disabled: boolean;
  run: (action: () => Promise<void>) => Promise<void>;
}) {
  const { t } = useTranslation();

  if (state.status !== "loaded") {
    return null;
  }
  const { showcase } = state;
  const index = showcase.products.findIndex((product) => product.id === productId);

  return (
    <div className="admin-form">
      <h3>{t("admin.featured")}</h3>
      <p>
        {index === -1
          ? t("admin.notFeatured")
          : t("admin.featuredAt", { number: index + 1, count: showcase.products.length })}
      </p>
      <div className="admin-actions">
        <ActionButton
          disabled={disabled}
          onClick={() =>
            void run(() => (index === -1 ? featureProduct(showcase, productId) : unfeatureProduct(showcase, productId)))
          }
        >
          {index === -1 ? t("admin.feature") : t("admin.stopFeaturing")}
        </ActionButton>
      </div>
    </div>
  );
}
