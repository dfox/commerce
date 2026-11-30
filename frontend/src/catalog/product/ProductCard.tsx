import { useTranslation } from "react-i18next";
import { ActionButton, buttonClass } from "../../ui/ActionButton";
import { formatMoney } from "../../money";
import { productPath } from "../published/product";
import type { Listing } from "./types";
import i18n from "../../i18n";

/**
 * One listing in the grid, whose photo and name open its page, with its price and what's left. A
 * product has a button that adds it, but a family has a link, since which of its products to add
 * is chosen on the page.
 */
export function ProductCard({
  product,
  inCart,
  canAdd,
  justAdded,
  onAdd,
}: {
  product: Listing;
  inCart: number;
  canAdd: boolean;
  justAdded: boolean;
  onAdd: (productId: string) => void;
}) {
  const { t } = useTranslation();

  return (
    <li className="flex flex-col gap-3">
      {/* The name's link says where it goes, so this one is left out of the tab order and reading order */}
      <a href={productPath(product.id)} tabIndex={-1} aria-hidden="true" className="block overflow-hidden bg-surface">
        {product.photos.length > 0 ? (
          <img
            className="block aspect-square w-full object-cover transition-transform duration-500 hover:scale-105"
            src={product.photos[0].url}
            alt=""
            loading="lazy"
          />
        ) : (
          <span className="block aspect-square w-full" />
        )}
      </a>
      <div className="flex items-baseline justify-between gap-4">
        <h3 className="m-0 text-base font-medium">
          <a href={productPath(product.id)} className="text-ink no-underline hover:text-accent">{product.name}</a>
        </h3>
        <p className="m-0 whitespace-nowrap">
          {product.family?.pricesDiffer ? t("products.priceFrom", { price: formatMoney(product.price) }) : formatMoney(product.price)}
        </p>
      </div>
      {product.family !== null && (
        <p className="m-0 text-sm text-muted">
          {product.family.options.map(({ name, count }) => t("products.optionCount", { name, values: count })).join(" · ")}
        </p>
      )}
      <p className="m-0 text-sm text-muted">
        {product.available === 0 ? t("products.outOfStock") : t("products.inStock", { count: product.available })}
        {inCart > 0 && ` · ${t("products.countInCart", { count: inCart })}`}
      </p>
      <div className="mt-auto">
        {product.family !== null ? (
          <a
            href={productPath(product.id)}
            className={`${buttonClass("secondary")} no-underline`}
            aria-label={t("products.chooseOptionsOf", { name: product.name })}
          >
            {t("products.chooseOptions")}
          </a>
        ) : product.available === 0 ? (
          <ActionButton variant="secondary" disabled aria-label={t("products.itemOutOfStock", { name: product.name })}>
            {t("products.outOfStock")}
          </ActionButton>
        ) : (
          <ActionButton
            variant="secondary"
            // The server would reject more than is available, and it still decides
            disabled={!canAdd || inCart >= product.available}
            aria-label={addLabel(product.name, justAdded)}
            onClick={() => onAdd(product.id)}
          >
            {justAdded ? t("products.added") : t("products.addToCart")}
          </ActionButton>
        )}
      </div>
    </li>
  );
}

/** An add button's name, which says what it did for a moment after it was pressed, as its text does */
export function addLabel(name: string, justAdded: boolean): string {
  return justAdded ? i18n.t("products.addedItem", { name }) : i18n.t("products.addItemToCart", { name });
}
