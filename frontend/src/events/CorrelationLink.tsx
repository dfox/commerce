import { useTranslation } from "react-i18next";
import { recordsPath } from "./records";

// A short correlation ID that links to everything its request or run led to
export function CorrelationLink({ id }: { id: string }) {
  const { t } = useTranslation();
  const short = id.slice(0, 8);

  return (
    <a
      href={recordsPath({ kind: "correlation", id })}
      className="text-ink hover:text-accent"
      title={id}
      aria-label={t("records.openCorrelation", { id: short })}
    >
      <code>{short}</code>
    </a>
  );
}
