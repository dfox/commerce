import i18n from "./i18n";

/** The amount is in the currency's smallest unit, such as cents */
export type Money = {
  amount: number;
  currency: string;
};

/** How many digits follow the decimal separator, such as 2 for dollars */
function fractionDigits(currency: string): number {
  const format = new Intl.NumberFormat("en", { style: "currency", currency });
  return format.resolvedOptions().maximumFractionDigits ?? 0;
}

export function formatMoney({ amount, currency }: Money): string {
  const format = new Intl.NumberFormat(i18n.language, { style: "currency", currency });
  return format.format(amount / 10 ** fractionDigits(currency));
}

/** The amount as someone would type it, in the chosen language and without a currency */
export function formatMoneyInput({ amount, currency }: Money): string {
  const digits = fractionDigits(currency);
  const format = new Intl.NumberFormat(i18n.language, {
    minimumFractionDigits: digits,
    maximumFractionDigits: digits,
    useGrouping: false,
    numberingSystem: "latn",
  });
  return format.format(amount / 10 ** digits);
}

/**
 * The amount in the currency's smallest unit, or null if the text isn't one. Either decimal
 * separator is fine, whatever the language. Group separators aren't, because "1,000" could mean
 * either 1 or 1000. This works on the digits because floats can't hold every price exactly.
 */
export function parseMoneyInput(text: string, currency: string): number | null {
  const digits = fractionDigits(currency);
  const match = /^(\d+)(?:[.,](\d+))?$/.exec(text.trim());
  if (!match || (match[2] ?? "").length > digits) {
    return null;
  }
  const amount = Number(match[1] + (match[2] ?? "").padEnd(digits, "0"));
  return Number.isSafeInteger(amount) ? amount : null;
}
