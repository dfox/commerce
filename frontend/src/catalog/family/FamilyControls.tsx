import { useEffect, useState } from "react";
import { useTranslation } from "react-i18next";
import { ActionButton } from "../../ui/ActionButton";
import { suggestedSku, toggled, variantTexts } from "./adminFamilies";
import { InvalidProductError } from "../../apiError";
import i18n, { LANGUAGES } from "../../i18n";
import { formatMoney, formatMoneyInput, parseMoneyInput } from "../../money";
import { ACTIONS, HEADING, INPUT, LABEL, PANEL } from "../../ui/ui";
import type { AdminFamily, AdminFamilyProduct, FamilyValue } from "./types";
import type { Attribute, ProductAttribute } from "../attribute/types";
import type { Money } from "../../types";
import { addFamilyProduct, addFamilyVariant, changeFamilyAttributes, createFamily, fetchFamily, updateFamilyText } from "./adminFamilyApi";
import { fetchEveryAttribute } from "../attribute/attributeApi";

/** What the panel's product has that a variant of it starts from */
type FamilyProductSource = {
  id: string;
  version: number;
  sku: string;
  attributes: ProductAttribute[];
  price: Money;
  familyId: string | null;
};

type Run = (action: () => Promise<void>) => Promise<void>;

type FamilyState =
  | { status: "loading" }
  | { status: "error"; message: string }
  | { status: "loaded"; family: AdminFamily };

/**
 * A product's family: a form that makes one from it, or if it's in one, the family's text, what
 * its products differ by, the products, and a form for another. As elsewhere, every change is made
 * from the version showing and the family is read again after it, whether or not it worked.
 */
export function FamilyControls({
  product,
  disabled,
  run,
  onError,
  onEdit,
}: {
  product: FamilyProductSource;
  disabled: boolean;
  run: Run;
  onError: (message: string) => void;
  onEdit: (productId: string) => void;
}) {
  const { t } = useTranslation();
  const { familyId } = product;
  const [attributes, setAttributes] = useState<Attribute[]>([]);
  const [state, setState] = useState<FamilyState>({ status: "loading" });
  const [reloads, setReloads] = useState(0);

  useEffect(() => {
    const controller = new AbortController();

    fetchEveryAttribute(controller.signal)
      .then(setAttributes)
      .catch((error: Error) => {
        if (!controller.signal.aborted) {
          onError(error.message);
        }
      });

    return () => controller.abort();
  }, [i18n.language]);

  // Read again when the product changes too, since its name and values are the family's as well
  useEffect(() => {
    if (familyId === null) {
      return;
    }
    const controller = new AbortController();

    fetchFamily(familyId, controller.signal)
      .then((family) => setState({ status: "loaded", family }))
      .catch((error: Error) => {
        if (!controller.signal.aborted) {
          setState({ status: "error", message: error.message });
        }
      });

    return () => controller.abort();
  }, [familyId, product.version, reloads, i18n.language]);

  const change: Run = async (action) => {
    await run(action);
    setReloads((count) => count + 1);
  };

  return (
    <div className={PANEL}>
      <h3 className={HEADING}>{t("admin.family")}</h3>
      {familyId === null && <MakeVariants product={product} attributes={attributes} disabled={disabled} run={run} />}
      {familyId !== null && state.status === "loading" && <p className="m-0">{t("loading")}</p>}
      {familyId !== null && state.status === "error" && <p className="m-0">{state.message}</p>}
      {familyId !== null && state.status === "loaded" && (
        <>
          <FamilyProducts
            family={state.family}
            productId={product.id}
            disabled={disabled}
            run={change}
            onEdit={onEdit}
          />
          {/* Keyed so that each form starts again from a family that has changed */}
          <AddVariant
            key={`variant-${state.family.version}`}
            family={state.family}
            product={product}
            disabled={disabled}
            run={change}
          />
          <FamilyAttributes
            key={`attributes-${state.family.version}`}
            family={state.family}
            attributes={attributes}
            disabled={disabled}
            run={change}
          />
          <FamilyText key={`text-${state.family.version}`} family={state.family} disabled={disabled} run={change} />
        </>
      )}
    </div>
  );
}

/** Makes a family from a product in none, which asks what its variants will differ by, and the product's own values */
function MakeVariants({
  product,
  attributes,
  disabled,
  run,
}: {
  product: FamilyProductSource;
  attributes: Attribute[];
  disabled: boolean;
  run: Run;
}) {
  const { t } = useTranslation();
  const [open, setOpen] = useState(false);
  const [picked, setPicked] = useState<string[]>([]);
  const [values, setValues] = useState<Record<string, string>>(() =>
    Object.fromEntries(product.attributes.map(({ attributeId, values: [first] }) => [attributeId, first])),
  );

  if (!open) {
    return (
      <div className={ACTIONS}>
        <ActionButton variant="small" aria-expanded={false} onClick={() => setOpen(true)}>
          {t("admin.makeVariants")}
        </ActionButton>
      </div>
    );
  }
  return (
    <>
      <AttributePicker legend={t("admin.variantsDifferBy")} attributes={attributes} picked={picked} onChange={setPicked} />
      <ValueFields attributes={namesOf(attributes, picked)} values={values} onChange={setValues} />
      <div className={ACTIONS}>
        <ActionButton
          variant="small"
          disabled={disabled || picked.length === 0}
          onClick={() => void run(() => createFamily(product.id, valuesFor(picked, values)))}
        >
          {t("admin.makeFamily")}
        </ActionButton>
        <ActionButton variant="small" onClick={() => setOpen(false)}>
          {t("admin.cancel")}
        </ActionButton>
      </div>
    </>
  );
}

function FamilyProducts({
  family,
  productId,
  disabled,
  run,
  onEdit,
}: {
  family: AdminFamily;
  productId: string;
  disabled: boolean;
  run: Run;
  onEdit: (productId: string) => void;
}) {
  const { t } = useTranslation();
  const describe = (product: AdminFamilyProduct) =>
    family.attributes.map(({ attributeId }) => product.values[attributeId]).join(", ");

  return (
    <ul className="m-0 flex list-none flex-col gap-2 p-0" aria-label={t("admin.variants")}>
      {family.products.map((product) => (
        <li key={product.id} className="flex flex-wrap items-center justify-between gap-3 text-sm">
          <span className={product.id === productId ? "font-medium" : undefined}>
            {describe(product)} <span className="text-muted">{`${product.sku} · ${formatMoney(product.price)}`}</span>
          </span>
          <span className={ACTIONS}>
            {!product.joined && (
              <ActionButton
                variant="small"
                disabled={disabled}
                aria-label={t("admin.finishAddingItem", { name: product.name })}
                onClick={() =>
                  void run(() =>
                    addFamilyProduct(
                      family,
                      product.sku,
                      family.attributes.map(({ attributeId }) => ({ attributeId, value: product.values[attributeId] })),
                    ),
                  )
                }
              >
                {t("admin.finishAdding")}
              </ActionButton>
            )}
            {product.id !== productId && (
              <ActionButton
                variant="small"
                aria-label={t("admin.editItem", { name: product.name })}
                onClick={() => onEdit(product.id)}
              >
                {t("admin.edit")}
              </ActionButton>
            )}
          </span>
        </li>
      ))}
    </ul>
  );
}

/** Adds a new product to the family, starting from the panel's, or one that exists already, by its SKU */
function AddVariant({
  family,
  product,
  disabled,
  run,
}: {
  family: AdminFamily;
  product: FamilyProductSource;
  disabled: boolean;
  run: Run;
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
      <legend className={`${HEADING} mb-3 p-0`}>{t("admin.addVariant")}</legend>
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

function FamilyAttributes({
  family,
  attributes,
  disabled,
  run,
}: {
  family: AdminFamily;
  attributes: Attribute[];
  disabled: boolean;
  run: Run;
}) {
  const { t } = useTranslation();
  const [picked, setPicked] = useState(() => family.attributes.map(({ attributeId }) => attributeId));

  return (
    <div className="flex flex-col gap-3">
      <AttributePicker legend={t("admin.variantsDifferBy")} attributes={attributes} picked={picked} onChange={setPicked} />
      <div className={ACTIONS}>
        <ActionButton
          variant="small"
          disabled={disabled || picked.length === 0}
          onClick={() => void run(() => changeFamilyAttributes(family, picked))}
        >
          {t("admin.saveFamilyAttributes")}
        </ActionButton>
      </div>
    </div>
  );
}

function FamilyText({ family, disabled, run }: { family: AdminFamily; disabled: boolean; run: Run }) {
  const { t } = useTranslation();
  const [texts, setTexts] = useState(() => ({
    ...Object.fromEntries(LANGUAGES.map(({ code }) => [code, { name: "", description: "" }])),
    ...family.translations,
  }));
  // Clearing a language removes it, and the server says so if that's the default one
  const filledIn = Object.fromEntries(
    Object.entries(texts).filter(([, { name, description }]) => name.trim() !== "" || description.trim() !== ""),
  );

  return (
    <fieldset className="m-0 flex flex-col gap-3 border-0 p-0">
      <legend className={`${HEADING} mb-3 p-0`}>{t("admin.familyText")}</legend>
      {Object.entries(texts).map(([code, text]) => (
        <div key={code} className="flex flex-col gap-3">
          <label className={LABEL}>
            {t("admin.nameIn", { language: languageName(code) })}
            <input
              className={INPUT}
              value={text.name}
              onChange={(event) => setTexts({ ...texts, [code]: { ...text, name: event.target.value } })}
            />
          </label>
          <label className={LABEL}>
            {t("admin.descriptionIn", { language: languageName(code) })}
            <textarea
              className={INPUT}
              rows={2}
              value={text.description}
              onChange={(event) => setTexts({ ...texts, [code]: { ...text, description: event.target.value } })}
            />
          </label>
        </div>
      ))}
      <div className={ACTIONS}>
        <ActionButton variant="small" disabled={disabled} onClick={() => void run(() => updateFamilyText(family, filledIn))}>
          {t("admin.saveFamilyText")}
        </ActionButton>
      </div>
    </fieldset>
  );
}

/** A box for each attribute, numbered in the order they were picked, which is the order a shopper chooses in */
function AttributePicker({
  legend,
  attributes,
  picked,
  onChange,
}: {
  legend: string;
  attributes: Attribute[];
  picked: string[];
  onChange: (picked: string[]) => void;
}) {
  return (
    <fieldset className="m-0 flex flex-wrap gap-x-4 gap-y-2 border-0 p-0">
      <legend className={`${HEADING} mb-3 p-0`}>{legend}</legend>
      {attributes.map(({ id, name }) => (
        <label key={id} className="flex cursor-pointer items-center gap-2 text-sm">
          <input
            className="accent-ink"
            type="checkbox"
            checked={picked.includes(id)}
            onChange={() => onChange(toggled(picked, id))}
          />
          {picked.includes(id) ? `${picked.indexOf(id) + 1}. ${name}` : name}
        </label>
      ))}
    </fieldset>
  );
}

function ValueFields({
  attributes,
  values,
  onChange,
}: {
  attributes: { attributeId: string; name: string }[];
  values: Record<string, string>;
  onChange: (values: Record<string, string>) => void;
}) {
  return (
    <div className="grid grid-cols-2 gap-4">
      {attributes.map(({ attributeId, name }) => (
        <label key={attributeId} className={LABEL}>
          {name}
          <input
            className={INPUT}
            value={values[attributeId] ?? ""}
            onChange={(event) => onChange({ ...values, [attributeId]: event.target.value })}
          />
        </label>
      ))}
    </div>
  );
}

function namesOf(attributes: Attribute[], ids: string[]): { attributeId: string; name: string }[] {
  return ids.map((id) => ({ attributeId: id, name: attributes.find((attribute) => attribute.id === id)?.name ?? id }));
}

function valuesFor(ids: string[], values: Record<string, string>): FamilyValue[] {
  return ids.map((attributeId) => ({ attributeId, value: values[attributeId] ?? "" }));
}

function languageName(code: string): string {
  return LANGUAGES.find((language) => language.code === code)?.name ?? code;
}
