import { useTranslation } from "react-i18next";
import { ActionButton } from "../../ui/ActionButton";
import { productChoosing } from "./families";
import type { FamilyDetails } from "./types";

/**
 * A choice for each attribute a family's products differ by, with a button for each value. One
 * that can't be chosen stays, so a shopper sees what there is, and says so. Choosing gives
 * `onChoose` the product it leads to.
 */
export function FamilyOptions({
  family,
  productId,
  disabled,
  onChoose,
}: {
  family: FamilyDetails;
  productId: string;
  disabled: boolean;
  onChoose: (productId: string) => void;
}) {
  const { t } = useTranslation();
  const current = family.products.find((product) => product.id === productId);
  if (current === undefined) {
    return null;
  }

  return (
    <div className="flex flex-col gap-4">
      {family.options.map(({ attributeId, name, values }) => (
        <div key={attributeId} role="group" aria-label={name} className="flex flex-col gap-2">
          <span className="text-xs font-medium uppercase tracking-widest text-muted" aria-hidden="true">
            {name}: {current.values[attributeId]}
          </span>
          <div className="flex flex-wrap gap-2">
            {values.map((value) => {
              const isCurrent = current.values[attributeId] === value;
              const chosen = productChoosing(family, current, attributeId, value);
              const unavailable = chosen === undefined;
              return (
                <ActionButton
                  key={value}
                  className={`cursor-pointer border border-solid bg-transparent px-4 py-2 font-sans text-sm text-ink focus-visible:outline-2 focus-visible:outline-offset-2 focus-visible:outline-accent ${
                    isCurrent ? "border-ink" : "border-line"
                  } ${unavailable ? "line-through opacity-50" : ""}`}
                  aria-pressed={isCurrent}
                  aria-label={unavailable ? t("productPage.unavailable", { value }) : value}
                  disabled={disabled || isCurrent || unavailable}
                  onClick={() => chosen !== undefined && onChoose(chosen.id)}
                >
                  {value}
                </ActionButton>
              );
            })}
          </div>
        </div>
      ))}
    </div>
  );
}
