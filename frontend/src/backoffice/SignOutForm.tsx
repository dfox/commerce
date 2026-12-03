import { useTranslation } from "react-i18next";

/**
 * Signs the admin out, of the shop and of Keycloak. It's a form's POST rather than a link, so
 * another site can't sign an admin out with a link of its own.
 */
export function SignOutForm() {
  const { t } = useTranslation();
  return (
    <form method="post" action="/auth/sign-out" className="m-0">
      <button
        type="submit"
        className="cursor-pointer border-0 bg-transparent p-0 text-xs font-medium uppercase tracking-widest text-ink hover:text-accent"
      >
        {t("admin.signOut")}
      </button>
    </form>
  );
}
