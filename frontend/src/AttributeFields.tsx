import { useEffect, useRef, useState, type KeyboardEvent } from "react";
import { useTranslation } from "react-i18next";
import { ActionButton } from "./ActionButton";
import { withValue, type Attribute, type ProductAttributeInput } from "./attributes";
import type { FieldProblem } from "./apiError";

/**
 * A product's values for each attribute it has. A value is typed and added, with the values other
 * products already have suggested, since the server tells "Blue" and "blue" apart and the shop
 * would then show both.
 */
export function AttributeFields({
  values,
  attributes,
  suggestions,
  problems,
  onChange,
}: {
  values: ProductAttributeInput[];
  // Every attribute, for naming the product's and picking another
  attributes: Attribute[];
  // The values products already have, by attribute ID
  suggestions: Map<string, string[]>;
  problems: FieldProblem[];
  onChange: (values: ProductAttributeInput[]) => void;
}) {
  const { t } = useTranslation();
  const unused = attributes.filter((attribute) => !values.some(({ attributeId }) => attributeId === attribute.id));
  const [adding, setAdding] = useState("");
  const toAdd = unused.find(({ id }) => id === adding) ?? unused[0];

  const setValues = (attributeId: string, changed: string[]) =>
    onChange(values.map((row) => (row.attributeId === attributeId ? { attributeId, values: changed } : row)));

  return (
    <fieldset className="attribute-fields">
      <legend>{t("admin.attributes")}</legend>
      {values.map((row) => (
        <AttributeRow
          key={row.attributeId}
          name={attributes.find(({ id }) => id === row.attributeId)?.name ?? row.attributeId}
          attributeId={row.attributeId}
          values={row.values}
          suggestions={suggestions.get(row.attributeId) ?? []}
          invalid={problems.some(({ field }) => field.startsWith(`attributes.${row.attributeId}`))}
          onChange={(changed) => setValues(row.attributeId, changed)}
        />
      ))}
      {toAdd && (
        <div className="admin-form-row">
          <label>
            {t("admin.attribute")}
            <select value={toAdd.id} onChange={(event) => setAdding(event.target.value)}>
              {unused.map(({ id, name }) => (
                <option key={id} value={id}>{name}</option>
              ))}
            </select>
          </label>
          <ActionButton onClick={() => onChange([...values, { attributeId: toAdd.id, values: [] }])}>
            {t("admin.addAttribute")}
          </ActionButton>
        </div>
      )}
    </fieldset>
  );
}

function AttributeRow({
  name,
  attributeId,
  values,
  suggestions,
  invalid,
  onChange,
}: {
  name: string;
  attributeId: string;
  values: string[];
  suggestions: string[];
  invalid: boolean;
  onChange: (values: string[]) => void;
}) {
  const { t } = useTranslation();
  const [typed, setTyped] = useState("");
  const inputRef = useRef<HTMLInputElement>(null);
  const listId = `attribute-values-${attributeId}`;

  // A new row is one the user just added, so they'll type its first value next
  useEffect(() => {
    if (values.length === 0) {
      inputRef.current?.focus();
    }
  }, []);

  function add() {
    if (typed.trim() !== "") {
      onChange(withValue(values, typed));
    }
    setTyped("");
  }

  // Enter would otherwise save the whole form
  function addOnEnter(event: KeyboardEvent<HTMLInputElement>) {
    if (event.key === "Enter") {
      event.preventDefault();
      add();
    }
  }

  return (
    <div className="attribute-row">
      <span className="attribute-name">{name}</span>
      <ul className="attribute-values">
        {values.map((value) => (
          <li key={value}>
            {value}
            <ActionButton
              aria-label={t("admin.removeValue", { value, name })}
              onClick={() => {
                onChange(values.filter((other) => other !== value));
                // The button is gone, so focus goes where another value would be typed
                inputRef.current?.focus();
              }}
            >
              ×
            </ActionButton>
          </li>
        ))}
      </ul>
      <input
        ref={inputRef}
        list={listId}
        value={typed}
        aria-label={t("admin.addValueTo", { name })}
        aria-invalid={invalid}
        onChange={(event) => setTyped(event.target.value)}
        onKeyDown={addOnEnter}
        // So a value typed but not added isn't lost when the form is saved
        onBlur={add}
      />
      <datalist id={listId}>
        {suggestions.filter((suggestion) => !values.includes(suggestion)).map((suggestion) => (
          <option key={suggestion} value={suggestion} />
        ))}
      </datalist>
      <ActionButton aria-label={t("admin.addValueTo", { name })} onClick={add}>
        {t("admin.addValue")}
      </ActionButton>
    </div>
  );
}
