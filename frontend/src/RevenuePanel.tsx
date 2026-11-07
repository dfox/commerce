import { useEffect, useState } from "react";
import { useTranslation } from "react-i18next";
import type { ConnectionStatus } from "./EventLog";
import { formatMoney, type Money } from "./money";

// The server sends the current total on connecting, and each new one after that, so a reconnect
// catches up by itself
export function RevenuePanel({ onChange }: { onChange: () => void }) {
  const { t } = useTranslation();
  const [total, setTotal] = useState<Money | null>(null);
  const [status, setStatus] = useState<ConnectionStatus>("connecting");

  useEffect(() => {
    const source = new EventSource("/admin/revenue");

    source.onopen = () => setStatus("connected");
    source.onerror = () =>
      setStatus(
        source.readyState === EventSource.CLOSED ? "disconnected" : "connecting",
      );
    source.onmessage = (message: MessageEvent<string>) => {
      setTotal(JSON.parse(message.data).total);
      onChange();
    };

    return () => source.close();
  }, []);

  return (
    <div className="revenue-panel">
      <h2>{t("admin.revenue")}</h2>
      <p role="status" className="revenue-total">{total ? formatMoney(total) : "—"}</p>
      <p role="status" className="event-log-status">{t(`eventLog.status.${status}`)}</p>
    </div>
  );
}
