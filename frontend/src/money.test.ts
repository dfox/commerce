import { afterEach, describe, expect, test } from "vitest";
import i18n from "./i18n";
import { formatMoney, formatMoneyInput, parseMoneyInput } from "./money";

afterEach(async () => {
  await i18n.changeLanguage("en-US");
});

describe("parseMoneyInput", () => {
  test("fills in the currency's decimal places", () => {
    expect(parseMoneyInput("19.99", "USD")).toBe("19.99");
    expect(parseMoneyInput("19.9", "USD")).toBe("19.90");
    expect(parseMoneyInput("19", "USD")).toBe("19.00");
    expect(parseMoneyInput(" 7 ", "USD")).toBe("7.00");
  });

  test("accepts either decimal separator", () => {
    expect(parseMoneyInput("19,99", "USD")).toBe("19.99");
  });

  test("rejects a group separator, since 1,000 could mean 1 or 1000", () => {
    expect(parseMoneyInput("1,000", "USD")).toBeNull();
    expect(parseMoneyInput("1,000.00", "USD")).toBeNull();
  });

  test("rejects a fraction of the smallest unit", () => {
    expect(parseMoneyInput("1.999", "USD")).toBeNull();
    expect(parseMoneyInput("100", "JPY")).toBe("100");
    expect(parseMoneyInput("100.5", "JPY")).toBeNull();
  });

  test("rejects what isn't an amount", () => {
    ["", " ", "-1", "1e3", "abc", "1.", ".5", "1.2.3"].forEach((text) => {
      expect(parseMoneyInput(text, "USD"), text).toBeNull();
    });
  });

  test("keeps every digit of an amount that a number couldn't hold", () => {
    expect(parseMoneyInput("12345678901234567890.5", "USD")).toBe("12345678901234567890.50");
  });
});

describe("formatMoney", () => {
  test("keeps every digit of a large amount", () => {
    expect(formatMoney({ amount: "12345678901234567890.99", currency: "USD" })).toBe(
      "$12,345,678,901,234,567,890.99",
    );
  });

  test("follows the chosen language", async () => {
    await i18n.changeLanguage("es");

    expect(formatMoney({ amount: "45.00", currency: "USD" })).toBe("45,00 US$");
  });
});

describe("formatMoneyInput", () => {
  test("can be read back by parseMoneyInput, in either language", async () => {
    const money = { amount: "1234567.50", currency: "USD" };

    expect(formatMoneyInput(money)).toBe("1234567.50");
    await i18n.changeLanguage("es");
    expect(formatMoneyInput(money)).toBe("1234567,50");
    expect(parseMoneyInput(formatMoneyInput(money), "USD")).toBe("1234567.50");
  });
});
