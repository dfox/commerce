import { useState } from "react";
import { useTranslation } from "react-i18next";
import { ActionButton } from "../../ui/ActionButton";
import { LANGUAGES } from "../../i18n";
import { ACTIONS, HEADING_TEXT, INPUT, LABEL } from "../../ui/ui";
import type { AdminFamily } from "./types";
import { updateFamilyText } from "./adminFamilyApi";
import type { RunAction } from "../../useAction";
import { languageName } from "./adminFamilies";

export function FamilyText({ family, disabled, run }: { family: AdminFamily; disabled: boolean; run: RunAction }) {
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
      <legend className={`${HEADING_TEXT} mb-3 p-0`}>{t("admin.familyText")}</legend>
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
