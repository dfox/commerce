import { INPUT, LABEL } from "../../ui/ui";

export function ValueFields({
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
