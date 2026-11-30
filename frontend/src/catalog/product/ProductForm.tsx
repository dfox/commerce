import { useState, type FormEvent } from "react";
import { useTranslation } from "react-i18next";
import { ActionButton, buttonClass } from "../../ui/ActionButton";
import { AttributeFields } from "../attribute/AttributeFields";
import { attributeInputs } from "../attribute/attributes";
import { InvalidProductError } from "../../apiError";
import i18n, { DEFAULT_LANGUAGE, LANGUAGES } from "../../i18n";
import { formatMoneyInput, parseMoneyInput } from "../../money";
import { ACTIONS, INPUT, LABEL, tabClass } from "../../ui/ui";
import type { FieldProblem } from "../../types";
import type { AdminProduct, ProductText } from "./types";
import { fetchEveryAttribute } from "../attribute/attributeApi";
import { fetchFacets } from "../search/searchApi";
import { createProduct, updateProduct } from "./adminProductApi";
import { editableTexts, filledInTexts, isInvalid, languagesWithProblems, editableAttributes } from "./productFields";
import type { RunAction } from "../../useAction";
import { useLoad } from "../../useLoad";

// What prices are typed in, because the server sets the currency of a new price
const STORE_CURRENCY = "USD";

export function ProductForm({
  product,
  disabled,
  run,
  onError,
  onCreated,
}: {
  product?: AdminProduct;
  disabled: boolean;
  run: RunAction;
  onError: (message: string) => void;
  onCreated?: (id: string) => void;
}) {
  const { t } = useTranslation();
  const [sku, setSku] = useState(product?.sku ?? "");
  const [texts, setTexts] = useState(() => editableTexts(product?.translations));
  const [price, setPrice] = useState(product ? formatMoneyInput(product.price) : "");
  const [attributeValues, setAttributeValues] = useState(() => editableAttributes(product));
  const [problems, setProblems] = useState<FieldProblem[]>([]);
  // One language shows at a time, starting with the one that the page is in
  const [language, setLanguage] = useState(() =>
    LANGUAGES.find(({ code }) => code === i18n.resolvedLanguage)?.code ?? DEFAULT_LANGUAGE,
  );
  // The version that the form's values came from, which reloading the list doesn't change, so
  // that saving can't silently overwrite a change made since
  const [version, setVersion] = useState(product?.version);

  const text = texts[language];
  const languageName = LANGUAGES.find(({ code }) => code === language)?.name ?? language;
  const withProblems = languagesWithProblems(problems);
  // Changing a field clears its problems, which the next save checks again
  const clearProblems = (field: string) =>
    setProblems((current) => current.filter((problem) => problem.field !== field));
  const setText = (change: Partial<ProductText>) =>
    setTexts((current) => ({ ...current, [language]: { ...text, ...change } }));
  const nameField = `translations.${language}.name`;
  const descriptionField = `translations.${language}.description`;

  // Every attribute, to name the product's and pick from, with the values products already have
  const choices = useLoad(
    (signal) => Promise.all([fetchEveryAttribute(signal), fetchFacets("", [], signal)]),
    [i18n.language],
    onError,
  ).state;
  const [attributes, facets] = choices.status === "loaded" ? choices.value : [[], []];
  const suggestions = new Map(facets.map((facet) => [facet.attributeId, facet.values.map(({ value }) => value)]));

  function load(latest: AdminProduct) {
    setTexts(editableTexts(latest.translations));
    setAttributeValues(editableAttributes(latest));
    setPrice(formatMoneyInput(latest.price));
    setVersion(latest.version);
    setProblems([]);
  }

  async function save() {
    const parsedPrice = parseMoneyInput(price, STORE_CURRENCY);
    if (parsedPrice === null) {
      throw new InvalidProductError([{ field: "price", error: "NOT_AN_AMOUNT" }]);
    }
    const fields = {
      translations: filledInTexts(texts),
      attributes: attributeInputs(attributeValues),
      price: parsedPrice,
    };

    if (product && version !== undefined) {
      load(await updateProduct(product.id, version, fields));
    }
    else {
      onCreated?.((await createProduct(sku, fields)).id);
    }
  }

  function submit(event: FormEvent) {
    event.preventDefault();
    if (disabled) {
      return;
    }
    setProblems([]);
    void run(async () => {
      try {
        await save();
      } catch (error) {
        if (error instanceof InvalidProductError) {
          setProblems(error.problems);
          // Otherwise the mistake could be in a language that isn't showing
          const invalid = languagesWithProblems(error.problems);
          if (invalid.length > 0 && !invalid.includes(language)) {
            setLanguage(invalid[0]);
          }
        }
        throw error;
      }
    });
  }

  return (
    <form className="flex flex-col gap-4" onSubmit={submit}>
      {product && product.version !== version && (
        <div className="flex flex-wrap items-center justify-between gap-3 border-x-0 border-y-0 border-l-2 border-solid border-accent bg-surface p-4" role="status">
          <p className="m-0">{t("admin.changedNotice")}</p>
          <ActionButton variant="small" disabled={disabled} onClick={() => load(product)}>
            {t("admin.loadLatest")}
          </ActionButton>
        </div>
      )}
      <div className="grid grid-cols-2 gap-4">
        <label className={LABEL}>
          {t("products.sku")}
          <input
            className={INPUT}
            value={sku}
            readOnly={product !== undefined}
            aria-invalid={isInvalid(problems, "sku")}
            onChange={(event) => {
              setSku(event.target.value);
              clearProblems("sku");
            }}
          />
        </label>
        <label className={LABEL}>
          {t("admin.priceIn", { currency: STORE_CURRENCY })}
          <input
            className={INPUT}
            inputMode="decimal"
            value={price}
            aria-invalid={isInvalid(problems, "price")}
            onChange={(event) => {
              setPrice(event.target.value);
              clearProblems("price");
            }}
          />
        </label>
      </div>
      <div className="flex flex-wrap gap-6" role="group" aria-label={t("admin.language")}>
        {LANGUAGES.map(({ code, name }) => {
          const hasProblem = withProblems.includes(code);
          const isEmpty = !(code in filledInTexts(texts));
          return (
            <ActionButton
              key={code}
              lang={code}
              aria-pressed={code === language}
              className={`${tabClass(code === language)} ${isEmpty ? "italic" : ""}`}
              aria-label={
                hasProblem
                  ? t("admin.languageHasProblem", { language: name })
                  : isEmpty
                    ? t("admin.languageEmpty", { language: name })
                    : name
              }
              onClick={() => setLanguage(code)}
            >
              {hasProblem ? `${name} ⚠` : name}
            </ActionButton>
          );
        })}
      </div>
      <label className={LABEL}>
        {t("admin.nameIn", { language: languageName })}
        <input
          className={INPUT}
          value={text.name}
          aria-invalid={isInvalid(problems, nameField)}
          onChange={(event) => {
            setText({ name: event.target.value });
            clearProblems(nameField);
          }}
        />
      </label>
      <label className={LABEL}>
        {t("admin.descriptionIn", { language: languageName })}
        <textarea
          className={INPUT}
          rows={3}
          value={text.description}
          aria-invalid={isInvalid(problems, descriptionField)}
          onChange={(event) => {
            setText({ description: event.target.value });
            clearProblems(descriptionField);
          }}
        />
      </label>
      <AttributeFields
        values={attributeValues}
        attributes={attributes}
        suggestions={suggestions}
        problems={problems}
        onChange={(changed) => {
          setAttributeValues(changed);
          setProblems((current) => current.filter(({ field }) => !field.startsWith("attributes")));
        }}
      />
      <div className={ACTIONS}>
        <button type="submit" className={buttonClass("primary")} aria-disabled={disabled}>
          {product ? t("admin.save") : t("admin.create")}
        </button>
      </div>
    </form>
  );
}
