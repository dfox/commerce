import { useEffect, useReducer } from "react";
import { HEADING } from "../ui/ui";
import { useTranslation } from "react-i18next";
import { formatMoney } from "../money";
import { openRevenue } from "./reportingApi";
import { applyEvent, initialRevenue } from "./revenueState";

// The server sends the current total on connecting, and each new one after that, so a reconnect
// catches up by itself
export function RevenuePanel({ onChange }: { onChange: () => void }) {
  const { t } = useTranslation();
  const [{ total, status }, dispatch] = useReducer(applyEvent, initialRevenue);

  useEffect(() => {
    const source = openRevenue();

    source.onopen = () => dispatch({ type: "Connected" });
    source.onerror = () => dispatch({ type: "ConnectionLost", closed: source.readyState === EventSource.CLOSED });
    source.onmessage = (message: MessageEvent<string>) => {
      dispatch({ type: "TotalReceived", total: JSON.parse(message.data).total });
      onChange();
    };

    return () => source.close();
  }, []);

  return (
    <div className="flex flex-wrap items-baseline justify-between gap-x-6 gap-y-2 bg-surface p-6">
      <h2 className={HEADING}>{t("admin.revenue")}</h2>
      <p role="status" className="m-0 text-xs text-muted">{t(`eventLog.status.${status}`)}</p>
      <p role="status" className="m-0 w-full text-4xl font-semibold tabular-nums">{total ? formatMoney(total) : "—"}</p>
    </div>
  );
}
