import { useEffect } from "react";
import { INPUT, LABEL } from "../ui/ui";
import { useTranslation } from "react-i18next";
import { buttonClass } from "../ui/ActionButton";
import { ENTITY_KINDS, entityTargetIn } from "../events/EntityLink";
import { ErrorBands, useErrorBands } from "../ui/ErrorBands";
import { PageHeader } from "../ui/PageHeader";
import { SignOutForm } from "../backoffice/SignOutForm";
import { EntityHistory } from "../events/EntityHistory";

/**
 * The entity log page: any entity's events, newest first, and the entity as it was straight after
 * any one of them. The entity is in the address, so following an ID to another entity is a link
 * like any other, and the back button returns to the one before.
 */
export function EntityLogApp() {
  const { t } = useTranslation();
  const { errors, showError, dismissError } = useErrorBands();
  const target = entityTargetIn(window.location.search);

  useEffect(() => {
    document.title = t("entityLog.title");
  }, [t]);

  return (
    <>
      <ErrorBands errors={errors} onDismiss={dismissError} />
      <PageHeader
        title={t("entityLog.title")}
        links={[
          { href: "/admin/events", label: t("eventLog.title") },
          { href: "/admin/records", label: t("records.title") },
          { href: "/admin", label: t("admin.backToAdmin") },
        ]}
        actions={<SignOutForm />}
      />
      <main className="mx-auto flex max-w-screen-2xl flex-col gap-8 px-4 py-8 sm:px-6">
        {/* A plain form, so showing an entity puts it in the address as a link to it does */}
        <form className="flex flex-wrap items-end gap-4" method="get" action="/admin/log">
          <label className={LABEL}>
            {t("entityLog.kind")}
            <select className={INPUT} name="kind" defaultValue={target?.kind ?? "orders"}>
              {ENTITY_KINDS.map((option) => (
                <option key={option} value={option}>{t(`entityLog.kinds.${option}`)}</option>
              ))}
            </select>
          </label>
          <label className={LABEL}>
            {t("entityLog.id")}
            <input className={`${INPUT} w-[38ch] max-w-full`} name="id" defaultValue={target?.id ?? ""} required spellCheck={false} />
          </label>
          <button type="submit" className={buttonClass("primary")}>{t("entityLog.show")}</button>
        </form>
        {target === null ? <p className="text-muted">{t("entityLog.choose")}</p> : <EntityHistory target={target} onError={showError} />}
      </main>
    </>
  );
}
