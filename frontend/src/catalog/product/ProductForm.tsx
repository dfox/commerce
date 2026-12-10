import { useEffect, useRef, useState, type FormEvent } from "react";
import { useTranslation } from "react-i18next";
import { buttonClass } from "../../ui/ActionButton";
import { AttributeFields } from "../attribute/AttributeFields";
import { attributeInputs } from "../attribute/attributes";
import { InvalidProductError } from "../../apiError";
import i18n, { DEFAULT_LANGUAGE, LANGUAGES } from "../../i18n";
import { formatMoneyInput, parseMoneyInput } from "../../money";
import { ACTIONS } from "../../ui/ui";
import type { FieldProblem } from "../../types";
import type { AdminProduct } from "./types";
import { fetchEveryAttribute } from "../attribute/attributeApi";
import { fetchFacets } from "../search/searchApi";
import { createProduct, updateProduct } from "./adminProductApi";
import { editableTexts, filledInTexts, isInvalid, languagesWithProblems, editableAttributes } from "./productFields";
import type { RunAction } from "../../useAction";
import { useLoad } from "../../useLoad";
import { LanguageTabs } from "../../ui/LanguageTabs";
import { NewerVersionNotice } from "../../ui/NewerVersionNotice";
import { TextField } from "../../ui/TextField";
import { ProductTextFields } from "./ProductTextFields";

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
  // Whether a save worked and the form waits for the product that the page reloads after it, which
  // it then shows, rather than what the save answered
  const saved = useRef(false);

  // Changing a field clears its problems, which the next save checks again
  const clearProblems = (field: string) =>
    setProblems((current) => current.filter((problem) => problem.field !== field));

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

  useEffect(() => {
    if (saved.current && product) {
      saved.current = false;
      load(product);
    }
  }, [product?.version]);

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
      await updateProduct(product.id, version, fields);
      saved.current = true;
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
      {product && product.version !== version && <NewerVersionNotice disabled={disabled} onLoad={() => load(product)} />}
      <div className="grid grid-cols-2 gap-4">
        <TextField
          label={t("products.sku")}
          value={sku}
          readOnly={product !== undefined}
          invalid={isInvalid(problems, "sku")}
          onChange={(event) => {
            setSku(event.target.value);
            clearProblems("sku");
          }}
        />
        <TextField
          label={t("admin.priceIn", { currency: STORE_CURRENCY })}
          inputMode="decimal"
          value={price}
          invalid={isInvalid(problems, "price")}
          onChange={(event) => {
            setPrice(event.target.value);
            clearProblems("price");
          }}
        />
      </div>
      <LanguageTabs
        chosen={language}
        withProblems={languagesWithProblems(problems)}
        isEmpty={(code) => !(code in filledInTexts(texts))}
        onChoose={setLanguage}
      />
      <ProductTextFields
        language={language}
        text={texts[language]}
        problems={problems}
        onChange={(change, field) => {
          setTexts((current) => ({ ...current, [language]: { ...current[language], ...change } }));
          clearProblems(field);
        }}
      />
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
