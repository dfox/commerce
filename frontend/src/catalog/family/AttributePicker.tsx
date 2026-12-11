import { toggled } from "./adminFamilies";
import { HEADING_TEXT } from "../../ui/ui";
import type { Attribute } from "../attribute/types";

/** A box for each attribute, numbered in the order they were picked, which is the order a shopper chooses in */
export function AttributePicker({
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
      <legend className={`${HEADING_TEXT} mb-3 p-0`}>{legend}</legend>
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
