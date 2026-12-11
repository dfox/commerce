import { useState } from "react";
import { useTranslation } from "react-i18next";
import { ActionButton } from "../../ui/ActionButton";
import { suggestedSku, variantTexts, valuesFor, languageName } from "./adminFamilies";
import { InvalidProductError } from "../../apiError";
import { formatMoneyInput, parseMoneyInput } from "../../money";
import { ACTIONS, HEADING_TEXT, INPUT, LABEL } from "../../ui/ui";
import type { AdminFamily, FamilyProductSource } from "./types";
import { addFamilyProduct, addFamilyVariant } from "./adminFamilyApi";
import type { RunAction } from "../../useAction";
import { ValueFields } from "./ValueFields";

/** Adds a new product to the family, starting from the panel's, or one that exists already, by its SKU */
export function AddVariant({
  family,
  product,
  disabled,
  run,
}: {
  family: AdminFamily;
  product: FamilyProductSource;
  disabled: boolean;
  run: RunAction;
}) {
  const { t } = useTranslation();
  const [values, setValues] = useState<Record<string, string>>({});
  // Each is suggested from the values until it's typed
  const [typedSku, setTypedSku] = useState<string | null>(null);
  const [typedNames, setTypedNames] = useState<Record<string, string>>({});
  const [price, setPrice] = useState(() => formatMoneyInput(product.price));

  const ids = family.attributes.map(({ attributeId }) => attributeId);
  const given = ids.map((id) => values[id] ?? "");
  const sku = typedSku ?? suggestedSku(family.products[0]?.sku ?? product.sku, given);
  const suggested = variantTexts(family.translations, given);
  const texts = Object.fromEntries(
    Object.entries(suggested).map(([code, text]) => [code, { ...text, name: typedNames[code] ?? text.name }]),
  );

  function addNew() {
    void run(async () => {
      const parsed = parseMoneyInput(price, product.price.currency);
      if (parsed === null) {
        throw new InvalidProductError([{ field: "price", error: "NOT_AN_AMOUNT" }]);
      }
      await addFamilyVariant(family, {
        sku,
        translations: texts,
        // What doesn't vary is the same for every variant, until it's edited
        attributes: product.attributes
          .filter(({ attributeId }) => !ids.includes(attributeId))
          .map(({ attributeId, values: kept }) => ({ attributeId, values: kept })),
        price: parsed,
        values: valuesFor(ids, values),
      });
    });
  }

  return (
    <fieldset className="m-0 flex flex-col gap-3 border-0 p-0">
      <legend className={`${HEADING_TEXT} mb-3 p-0`}>{t("admin.addVariant")}</legend>
      <ValueFields attributes={family.attributes} values={values} onChange={setValues} />
      <div className="grid grid-cols-2 gap-4">
        <label className={LABEL}>
          {t("products.sku")}
          <input className={INPUT} value={sku} onChange={(event) => setTypedSku(event.target.value)} />
        </label>
        <label className={LABEL}>
          {t("admin.priceIn", { currency: product.price.currency })}
          <input className={INPUT} inputMode="decimal" value={price} onChange={(event) => setPrice(event.target.value)} />
        </label>
      </div>
      {Object.entries(texts).map(([code, { name }]) => (
        <label key={code} className={LABEL}>
          {t("admin.nameIn", { language: languageName(code) })}
          <input
            className={INPUT}
            value={name}
            onChange={(event) => setTypedNames({ ...typedNames, [code]: event.target.value })}
          />
        </label>
      ))}
      <div className={ACTIONS}>
        <ActionButton variant="small" disabled={disabled} onClick={addNew}>
          {t("admin.createVariant")}
        </ActionButton>
        <ActionButton
          variant="small"
          disabled={disabled}
          onClick={() => void run(() => addFamilyProduct(family, sku, valuesFor(ids, values)))}
        >
          {t("admin.addExisting")}
        </ActionButton>
      </div>
    </fieldset>
  );
}
