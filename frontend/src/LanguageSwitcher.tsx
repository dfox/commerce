import { useTranslation } from "react-i18next";
import { chooseLanguage, LANGUAGES } from "./i18n";

export function LanguageSwitcher() {
  const { t, i18n } = useTranslation();

  return (
    <label className="language-switcher">
      {t("language")}{" "}
      <select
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
