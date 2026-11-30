import { useTranslation } from "react-i18next";
import { ActionButton } from "./ActionButton";
import { LANGUAGES } from "../i18n";
import { tabClass } from "./ui";

/**
 * A button for each language, of which `chosen` shows. One the server found problems in is marked,
 * so a mistake can't hide behind another language, and one with nothing in it is in italics.
 */
export function LanguageTabs({
  chosen,
  withProblems,
  isEmpty,
  onChoose,
}: {
  chosen: string;
  withProblems: string[];
  isEmpty: (code: string) => boolean;
  onChoose: (code: string) => void;
}) {
  const { t } = useTranslation();

  return (
    <div className="flex flex-wrap gap-6" role="group" aria-label={t("admin.language")}>
      {LANGUAGES.map(({ code, name }) => {
        const hasProblem = withProblems.includes(code);
        const empty = isEmpty(code);
        return (
          <ActionButton
            key={code}
            lang={code}
            aria-pressed={code === chosen}
            className={`${tabClass(code === chosen)} ${empty ? "italic" : ""}`}
            aria-label={
              hasProblem
                ? t("admin.languageHasProblem", { language: name })
                : empty
                  ? t("admin.languageEmpty", { language: name })
                  : name
            }
            onClick={() => onChoose(code)}
          >
            {hasProblem ? `${name} ⚠` : name}
          </ActionButton>
        );
      })}
    </div>
  );
}
