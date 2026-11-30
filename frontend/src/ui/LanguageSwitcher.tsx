import { useTranslation } from "react-i18next";
import { chooseLanguage, LANGUAGES } from "../i18n";

/** A choice of language, named only for screen readers, since the choices name themselves */
export function LanguageSwitcher() {
  const { t, i18n } = useTranslation();

  return (
    <label>
      <span className="sr-only">{t("language")}</span>
      <select
        className="cursor-pointer border-0 bg-transparent font-sans text-xs font-medium uppercase tracking-widest text-ink"
        value={i18n.resolvedLanguage}
        onChange={(event) => chooseLanguage(event.target.value)}
      >
        {LANGUAGES.map(({ code, name }) => (
          <option key={code} value={code} lang={code}>
            {name}
          </option>
        ))}
      </select>
    </label>
  );
}
