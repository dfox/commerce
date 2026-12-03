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

// A node that's still starting answers 503 with Retry-After, and the balancer passes the answer on
// when every node is starting, so a read waits as it says and asks again, a few times
const READ_RETRIES = 3;

// Longer than a starting node asks for, so a Retry-After that's wrong can't hold a page for minutes
const MAX_RETRY_WAIT_MS = 10_000;

// When a 503 doesn't say how long to wait
const DEFAULT_RETRY_WAIT_MS = 1_000;

/**
 * How long a 503 asks a client to wait before trying again, in milliseconds, from its Retry-After,
 * which is a number of seconds or a date. A missing or unreadable one waits a second, and none
 * waits longer than ten.
 */
export function retryWaitOf(retryAfter: string | null, now: number = Date.now()): number {
  if (retryAfter === null) {
    return DEFAULT_RETRY_WAIT_MS;
  }
  const seconds = Number(retryAfter.trim());
  const date = Date.parse(retryAfter);
  const wait = retryAfter.trim() !== "" && Number.isFinite(seconds) ? seconds * 1000
    : Number.isNaN(date) ? DEFAULT_RETRY_WAIT_MS
    : date - now;
  return Math.min(Math.max(wait, 0), MAX_RETRY_WAIT_MS);
}

/** Waits [ms], or rejects as soon as [signal] is aborted, so a page that's gone stops waiting */
function wait(ms: number, signal: AbortSignal | null | undefined): Promise<void> {
  return new Promise((resolve, reject) => {
    if (signal?.aborted) {
      reject(signal.reason);
      return;
    }
    const timer = setTimeout(resolve, ms);
    signal?.addEventListener("abort", () => {
      clearTimeout(timer);
      reject(signal.reason);
    }, { once: true });
  });
}

/**
 * A request that asks for product text in the chosen language. When the server can't be
 * reached at all, the browser's own message would be in its wording and language, so it's
 * replaced with ours. A cancelled request keeps its error, since nobody shows it.
 *
 * A read answered with 503, as a node that's still starting answers, is asked again after
 * the wait its Retry-After gives, up to three more times, and the last answer is returned.
 * A write isn't, since its 503 can be a payment the processor refused as unavailable, which
 * mustn't be sent twice.
 *
 * A request answered 401 is an admin's whose session has run out, so the page is sent to sign in
 * again, and comes back here afterwards. The shop's own routes never answer 401.
 */
export async function apiFetch(path: string, init?: RequestInit): Promise<Response> {
  const headers = new Headers(init?.headers);
  headers.set("Accept-Language", i18n.language);
  const method = (init?.method ?? "GET").toUpperCase();
  const read = method === "GET" || method === "HEAD";
  let response = await send(path, { ...init, headers });
  for (let retry = 0; read && response.status === 503 && retry < READ_RETRIES; retry++) {
    await wait(retryWaitOf(response.headers.get("Retry-After")), init?.signal);
    response = await send(path, { ...init, headers });
  }
  if (response.status === 401) {
    location.assign(`/auth/sign-in?to=${encodeURIComponent(location.pathname + location.search)}`);
  }
  return response;
}

/** Sends one request, replacing the browser's message when the server can't be reached */
async function send(path: string, init: RequestInit): Promise<Response> {
  try {
    return await fetch(path, init);
  } catch (error) {
    if (init.signal?.aborted) {
      throw error;
    }
    throw new Error(i18n.t("errors.network"), { cause: error });
  }
}

export default i18n;
