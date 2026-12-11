import { useTranslation } from "react-i18next";
import { ActionButton } from "./ActionButton";

/** Says that what's being edited has changed since the form was filled, and offers to load the change */
export function NewerVersionNotice({ disabled, onLoad }: { disabled: boolean; onLoad: () => void }) {
  const { t } = useTranslation();

  return (
    <div className="flex flex-wrap items-center justify-between gap-3 border-y-0 border-r-0 border-l-2 border-solid border-accent bg-surface p-4" role="status">
      <p className="m-0">{t("admin.changedNotice")}</p>
      <ActionButton variant="small" disabled={disabled} onClick={onLoad}>
        {t("admin.loadLatest")}
      </ActionButton>
    </div>
  );
}
