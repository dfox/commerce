import { useState } from "react";
import { useTranslation } from "react-i18next";
import { ActionButton } from "../../ui/ActionButton";
import { ACTIONS } from "../../ui/ui";
import type { AdminFamily } from "./types";
import type { Attribute } from "../attribute/types";
import { changeFamilyAttributes } from "./adminFamilyApi";
import type { RunAction } from "../../useAction";
import { AttributePicker } from "./AttributePicker";

export function FamilyAttributes({
  family,
  attributes,
  disabled,
  run,
}: {
  family: AdminFamily;
  attributes: Attribute[];
  disabled: boolean;
  run: RunAction;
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
