import { useEffect } from "react";
import { useTranslation } from "react-i18next";
import { EventLog } from "../events/EventLog";
import { PageHeader } from "../ui/PageHeader";
import { SignOutForm } from "../backoffice/SignOutForm";

// The event log page, which has the whole window for the stream
export function EventLogApp() {
  const { t } = useTranslation();

  useEffect(() => {
    document.title = t("eventLog.title");
  }, [t]);

  return (
    <>
      <PageHeader
        title={t("eventLog.title")}
        links={[
          { href: "/admin/log", label: t("entityLog.title") },
          { href: "/admin/records", label: t("records.title") },
          { href: "/admin", label: t("admin.backToAdmin") },
        ]}
        actions={<SignOutForm />}
      />
      <main className="mx-auto max-w-screen-2xl px-4 py-8 sm:px-6">
        <EventLog />
      </main>
    </>
  );
}
