import i18n from "i18next";
import { initReactI18next } from "react-i18next";
import en from "./locales/en.json";
import es from "./locales/es.json";

// Each language is named in its own language, so people can find theirs whatever is showing
export const LANGUAGES = [
  { code: "en", name: "English" },
  { code: "es", name: "Español" },
];

// The language that every product has text in, on the server
export const DEFAULT_LANGUAGE = "en";

const LANGUAGE_KEY = "language";

// Storage can be unavailable, for example in a private window, and the choice is only a
// convenience, so the page carries on without it
function savedLanguage(): string | null {
  try {
    return localStorage.getItem(LANGUAGE_KEY);
  } catch {
    return null;
  }
}

export function chooseLanguage(code: string) {
  void i18n.changeLanguage(code);
  try {
    localStorage.setItem(LANGUAGE_KEY, code);
  } catch {
    // The choice just won't outlast this page
  }
}

// The tests run in Node, which has no page to label
i18n.on("languageChanged", () => {
  if (typeof document !== "undefined") {
    document.documentElement.lang = i18n.resolvedLanguage ?? "en";
  }
});

// Until a language is chosen, it stays as the browser's even when there's no translation for
// it, so dates and times keep following the browser's locale while the text falls back to English
void i18n.use(initReactI18next).init({
  lng: savedLanguage() ?? navigator.language,
  fallbackLng: "en",
  // Comparing to English makes a missing translation a compile error
  resources: {
    en: { translation: en },
    es: { translation: es satisfies typeof en },
  },
  // Resources are bundled, so this is ready before the first render
  initAsync: false,
  // React already escapes what it renders
  interpolation: { escapeValue: false },
});

/**
 * A request that asks for product text in the chosen language. When the server can't be
 * reached at all, the browser's own message would be in its wording and language, so it's
 * replaced with ours. A cancelled request keeps its error, since nobody shows it.
 */
export async function apiFetch(path: string, init?: RequestInit): Promise<Response> {
  const headers = new Headers(init?.headers);
  headers.set("Accept-Language", i18n.language);
  try {
    return await fetch(path, { ...init, headers });
  } catch (error) {
    if (init?.signal?.aborted) {
      throw error;
    }
    throw new Error(i18n.t("errors.network"), { cause: error });
  }
}

export default i18n;
