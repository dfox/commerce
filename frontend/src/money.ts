import i18n from "./i18n";

/** The amount is in the currency's smallest unit, such as cents */
export type Money = {
  amount: number;
  currency: string;
};

export function formatMoney({ amount, currency }: Money): string {
  const format = new Intl.NumberFormat(i18n.language, { style: "currency", currency });
  const digits = format.resolvedOptions().maximumFractionDigits ?? 0;
  return format.format(amount / 10 ** digits);
}
