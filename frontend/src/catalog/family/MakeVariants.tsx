import { useState } from "react";
import { useTranslation } from "react-i18next";
import { ActionButton } from "../../ui/ActionButton";
import { ACTIONS } from "../../ui/ui";
import type { Attribute } from "../attribute/types";
import { createFamily } from "./adminFamilyApi";
import type { RunAction } from "../../useAction";
import type { FamilyProductSource } from "./types";
import { AttributePicker } from "./AttributePicker";
import { ValueFields } from "./ValueFields";
import { namesOf, valuesFor } from "./adminFamilies";

/** Makes a family from a product in none, which asks what its variants will differ by, and the product's own values */
export function MakeVariants({
  product,
  attributes,
  disabled,
  run,
}: {
  product: FamilyProductSource;
  attributes: Attribute[];
  disabled: boolean;
  run: RunAction;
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
