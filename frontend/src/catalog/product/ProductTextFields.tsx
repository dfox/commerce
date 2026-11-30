import { useTranslation } from "react-i18next";
import { INPUT, LABEL } from "../../ui/ui";
import { TextField } from "../../ui/TextField";
import { LANGUAGES } from "../../i18n";
import { isInvalid } from "./productFields";
import type { ProductText } from "./types";
import type { FieldProblem } from "../../types";

/** A product's name and description in one language, marked where the server found a problem */
export function ProductTextFields({
  language,
  text,
  problems,
  onChange,
}: {
  language: string;
  text: ProductText;
  problems: FieldProblem[];
  // Says what changed, and the field it's in, whose problems the next save checks again
  onChange: (change: Partial<ProductText>, field: string) => void;
}) {
  const { t } = useTranslation();
  const languageName = LANGUAGES.find(({ code }) => code === language)?.name ?? language;
  const nameField = `translations.${language}.name`;
  const descriptionField = `translations.${language}.description`;

  return (
    <>
      <TextField
        label={t("admin.nameIn", { language: languageName })}
        value={text.name}
        invalid={isInvalid(problems, nameField)}
        onChange={(event) => onChange({ name: event.target.value }, nameField)}
      />
      <label className={LABEL}>
        {t("admin.descriptionIn", { language: languageName })}
        <textarea
          className={INPUT}
          rows={3}
          value={text.description}
          aria-invalid={isInvalid(problems, descriptionField)}
          onChange={(event) => onChange({ description: event.target.value }, descriptionField)}
        />
      </label>
    </>
  );
}
