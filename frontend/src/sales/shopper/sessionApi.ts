import { responseError } from "../../apiError";
import i18n, { apiFetch } from "../../i18n";

/** Whether the visitor signed in, which is false for an anonymous shopper and a visitor with no session */
export async function fetchSignedIn(signal?: AbortSignal): Promise<boolean> {
  const response = await apiFetch("/auth/session", { signal });
  if (!response.ok) {
    throw await responseError(response, i18n.t("errors.loadSession"));
  }
  const session: { signedIn: boolean } = await response.json();
  return session.signedIn;
}

/** Where to send the browser to sign in, which comes back to this page afterwards */
export function signInPath(): string {
  return `/auth/sign-in?to=${encodeURIComponent(location.pathname + location.search)}`;
}
