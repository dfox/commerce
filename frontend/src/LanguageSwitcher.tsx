import { useTranslation } from "react-i18next";
import { chooseLanguage, LANGUAGES } from "./i18n";

/** A choice of language, which a `compact` one, as the shop's header has, names only for screen readers */
export function LanguageSwitcher({ compact = false }: { compact?: boolean }) {
  const { t, i18n } = useTranslation();

  return (
    <label className={compact ? undefined : "language-switcher"}>
      <span className={compact ? "sr-only" : undefined}>{t("language")}</span>{" "}
      <select
        className={compact ? "cursor-pointer border-0 bg-transparent font-sans text-xs font-medium uppercase tracking-widest text-ink" : undefined}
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
