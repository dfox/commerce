import { useEffect } from "react";
import { useTranslation } from "react-i18next";
import { EventLog } from "./EventLog";
import { PageHeader } from "./PageHeader";

// The event log page, which has the whole window for the stream
export function EventLogApp() {
  const { t } = useTranslation();

  useEffect(() => {
    document.title = t("eventLog.title");
  }, [t]);

  return (
    <main>
      <PageHeader
        title={t("eventLog.title")}
        links={[
          { href: "/admin/log", label: t("entityLog.title") },
          { href: "/admin", label: t("admin.backToAdmin") },
        ]}
      />
      <EventLog />
    </main>
  );
}
