import { useEffect, useRef, useState } from "react";
import { Trans, useTranslation } from "react-i18next";
import { ActionButton } from "../../ui/ActionButton";
import { formatMoney } from "../../money";
import { EXPIRY_RECHECK_MS, TEST_CARDS } from "./checkout";
import type { Checkout } from "./types";
import type { Money } from "../../types";

function formatRemaining(milliseconds: number): string {
  const seconds = Math.ceil(Math.max(milliseconds, 0) / 1000);
  return `${Math.floor(seconds / 60)}:${String(seconds % 60).padStart(2, "0")}`;
}

export function CheckoutTotal({ total }: { total: Money }) {
  return (
    <p className="m-0 text-lg">
      <Trans i18nKey="checkout.total" values={{ total: formatMoney(total) }} components={{ strong: <strong /> }} />
    </p>
  );
}

/** The checkout's total and timer, the test card to pay with, and the buttons that pay or cancel */
export function CheckoutPanel({
  checkout,
  disabled,
  onExpired,
  onPlaceOrder,
  onCancel,
}: {
  checkout: Checkout;
  disabled: boolean;
  onExpired: () => void;
  onPlaceOrder: (paymentMethod: string) => void;
  onCancel: () => void;
}) {
  const { t } = useTranslation();
  const [now, setNow] = useState(Date.now);
  // A declined card leaves the checkout open, so the shopper can pick another and try again
  const [card, setCard] = useState<string>(TEST_CARDS[0].token);

  useEffect(() => {
    const timer = setInterval(() => setNow(Date.now()), 1000);
    return () => clearInterval(timer);
  }, []);

  const remaining = Date.parse(checkout.expiresAt) - now;
  const expired = remaining <= 0;

  // The interval outlives the render it was made in, so it calls the latest onExpired, which
  // knows whether an action is running
  const latestOnExpired = useRef(onExpired);
  latestOnExpired.current = onExpired;

  // Asks until the server agrees it has expired, which unmounts the panel and stops the asking
  useEffect(() => {
    if (!expired) {
      return;
    }
    latestOnExpired.current();
    const timer = setInterval(() => latestOnExpired.current(), EXPIRY_RECHECK_MS);
    return () => clearInterval(timer);
  }, [expired]);

  return (
    <>
      <CheckoutTotal total={checkout.total} />
      <p className="m-0 text-muted">
        <Trans
          i18nKey="checkout.reservedFor"
          values={{ remaining: formatRemaining(remaining) }}
          components={{ strong: <strong className="text-ink" /> }}
        />
      </p>
      <label className="flex flex-col gap-2 text-xs font-medium uppercase tracking-widest text-muted">
        {t("checkout.card")}
        <select
          value={card}
          className="border border-solid border-line bg-canvas px-3 py-3 font-sans text-base normal-case tracking-normal text-ink"
          onChange={(event) => setCard(event.target.value)}
        >
          {TEST_CARDS.map(({ token, label }) => (
            <option key={token} value={token}>
              {t(label)}
            </option>
          ))}
        </select>
      </label>
      <ActionButton variant="primary" disabled={disabled} onClick={() => onPlaceOrder(card)}>
        {t("checkout.placeOrder")}
      </ActionButton>
      <ActionButton variant="quiet" className="self-center" disabled={disabled} onClick={onCancel}>
        {t("checkout.cancel")}
      </ActionButton>
    </>
  );
}
