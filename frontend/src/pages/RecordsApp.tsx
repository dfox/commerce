import { useEffect } from "react";
import { INPUT, LABEL } from "../ui/ui";
import { useTranslation } from "react-i18next";
import { buttonClass } from "../ui/ActionButton";
import { ErrorBands, useErrorBands } from "../ui/ErrorBands";
import { PageHeader } from "../ui/PageHeader";
import { SignOutForm } from "../backoffice/SignOutForm";
import { RecordList } from "../events/RecordList";
import { recordsTargetIn } from "../events/records";

/**
 * The records page: everything one request or run led to, across every context, or everything done
 * for one actor. What it shows is in the address, so a correlation ID or an actor elsewhere is a
 * link like any other.
 */
export function RecordsApp() {
  const { t } = useTranslation();
  const { errors, showError, dismissError } = useErrorBands();
  const target = recordsTargetIn(window.location.search);

  useEffect(() => {
    document.title = t("records.title");
  }, [t]);

  return (
    <>
      <ErrorBands errors={errors} onDismiss={dismissError} />
      <PageHeader
        title={t("records.title")}
        links={[
          { href: "/admin/events", label: t("eventLog.title") },
          { href: "/admin/log", label: t("entityLog.title") },
          { href: "/admin", label: t("admin.backToAdmin") },
        ]}
        actions={<SignOutForm />}
      />
      <main className="mx-auto flex max-w-screen-2xl flex-col gap-8 px-4 py-8 sm:px-6">
        {/* Plain forms, so finding records puts what was asked for in the address, as a link does */}
        <div className="flex flex-wrap items-end gap-8">
          <form className="flex flex-wrap items-end gap-4" method="get" action="/admin/records">
            <label className={LABEL}>
              {t("records.correlationId")}
              <input
                className={`${INPUT} w-[38ch] max-w-full`}
                name="correlationId"
                defaultValue={target?.kind === "correlation" ? target.id : ""}
                required
                spellCheck={false}
              />
            </label>
            <button type="submit" className={buttonClass("primary")}>{t("records.find")}</button>
          </form>
          <form className="flex flex-wrap items-end gap-4" method="get" action="/admin/records">
            <label className={LABEL}>
              {t("records.actor")}
              <input
                className={`${INPUT} w-[46ch] max-w-full`}
                name="actor"
                defaultValue={target?.kind === "actor" ? target.actor : ""}
                placeholder="shopper:…"
                required
                spellCheck={false}
              />
            </label>
            <button type="submit" className={buttonClass("secondary")}>{t("records.find")}</button>
          </form>
        </div>
        {target === null ? <p className="text-muted">{t("records.choose")}</p> : <RecordList target={target} onError={showError} />}
      </main>
    </>
  );
}
