import { useTranslation } from "react-i18next";
import { useLoad } from "../../useLoad";
import { fetchSignedIn, signInPath } from "./sessionApi";

const LINK = "text-ink no-underline hover:text-accent";

/**
 * Offers to sign the shopper in, or out once they have. Signing in moves the cart they have to
 * their account. Signing out is a form's POST, so another site can't sign them out with a link.
 * Until the session is read, or if it can't be, it shows nothing, since neither would be right.
 */
export function SignInLink() {
  const { t } = useTranslation();
  const { state } = useLoad(fetchSignedIn, []);

  if (state.status !== "loaded") {
    return null;
  }
  if (!state.value) {
    return <a href={signInPath()} className={LINK}>{t("header.signIn")}</a>;
  }
  return (
    <form method="post" action="/auth/sign-out" className="m-0">
      <button
        type="submit"
        className="cursor-pointer border-0 bg-transparent p-0 text-xs font-medium uppercase tracking-widest text-ink hover:text-accent"
      >
        {t("header.signOut")}
      </button>
    </form>
  );
}
