import i18n from "./i18n";

/**
 * The amount is a decimal string in the currency's main unit, such as "19.99" for dollars. It's a
 * string because a number can't hold every amount exactly.
 */
export type Money = {
  amount: string;
  currency: string;
};

/** How many digits follow the decimal separator, such as 2 for dollars */
function fractionDigits(currency: string): number {
  const format = new Intl.NumberFormat("en", { style: "currency", currency });
  return format.resolvedOptions().maximumFractionDigits ?? 0;
}

// Formatting a decimal string, rather than a number, keeps every digit
function formatDecimal(format: Intl.NumberFormat, amount: string): string {
  return format.format(amount as Intl.StringNumericLiteral);
}

export function formatMoney({ amount, currency }: Money): string {
  const format = new Intl.NumberFormat(i18n.language, { style: "currency", currency });
  return formatDecimal(format, amount);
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
  return formatDecimal(format, amount);
}

/**
 * The amount as a decimal string for the server, or null if the text isn't one. Either decimal
 * separator is fine, whatever the language. Group separators aren't, because "1,000" could mean
 * either 1 or 1000. This works on the digits, so any amount stays exact.
 */
export function parseMoneyInput(text: string, currency: string): string | null {
  const digits = fractionDigits(currency);
  const match = /^(\d+)(?:[.,](\d+))?$/.exec(text.trim());
  if (!match || (match[2] ?? "").length > digits) {
    return null;
  }
  return digits === 0 ? match[1] : `${match[1]}.${(match[2] ?? "").padEnd(digits, "0")}`;
}
