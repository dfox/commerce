import { useEffect, useRef, useState, type KeyboardEvent } from "react";
import { HEADING_TEXT, INPUT, LABEL } from "../../ui/ui";
import { useTranslation } from "react-i18next";
import { ActionButton } from "../../ui/ActionButton";
import { withValue } from "./attributes";
import type { Attribute, ProductAttributeInput } from "./types";
import type { FieldProblem } from "../../types";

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
    <fieldset className="m-0 flex flex-col gap-3 border-0 p-0">
      <legend className={`${HEADING_TEXT} mb-3 p-0`}>{t("admin.attributes")}</legend>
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
        <div className="flex flex-wrap items-end gap-3">
          <label className={LABEL}>
            {t("admin.attribute")}
            <select className={INPUT} value={toAdd.id} onChange={(event) => setAdding(event.target.value)}>
              {unused.map(({ id, name }) => (
                <option key={id} value={id}>{name}</option>
              ))}
            </select>
          </label>
          <ActionButton variant="small" onClick={() => onChange([...values, { attributeId: toAdd.id, values: [] }])}>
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
    <div className="flex flex-wrap items-center gap-2 bg-surface p-3">
      <span className="min-w-24 text-sm font-medium">{name}</span>
      <ul className="m-0 flex list-none flex-wrap gap-2 p-0">
        {values.map((value) => (
          <li key={value} className="flex items-center gap-1 border border-solid border-line bg-canvas py-0.5 pr-1 pl-2 text-sm">
            {value}
            <ActionButton
              className="cursor-pointer border-0 bg-transparent px-1 font-sans text-base text-muted hover:text-ink"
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
        className={`${INPUT} w-36`}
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
      <ActionButton variant="small" aria-label={t("admin.addValueTo", { name })} onClick={add}>
        {t("admin.addValue")}
      </ActionButton>
    </div>
  );
}
