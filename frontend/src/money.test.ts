import assert from "node:assert/strict";
import { afterEach, describe, test } from "node:test";
import i18n from "./i18n";
import { formatMoney, formatMoneyInput, parseMoneyInput } from "./money";

afterEach(async () => {
  await i18n.changeLanguage("en-US");
});

describe("parseMoneyInput", () => {
  test("fills in the currency's decimal places", () => {
    assert.equal(parseMoneyInput("19.99", "USD"), "19.99");
    assert.equal(parseMoneyInput("19.9", "USD"), "19.90");
    assert.equal(parseMoneyInput("19", "USD"), "19.00");
    assert.equal(parseMoneyInput(" 7 ", "USD"), "7.00");
  });

  test("accepts either decimal separator", () => {
    assert.equal(parseMoneyInput("19,99", "USD"), "19.99");
  });

  test("rejects a group separator, since 1,000 could mean 1 or 1000", () => {
    assert.equal(parseMoneyInput("1,000", "USD"), null);
    assert.equal(parseMoneyInput("1,000.00", "USD"), null);
  });

  test("rejects a fraction of the smallest unit", () => {
    assert.equal(parseMoneyInput("1.999", "USD"), null);
    assert.equal(parseMoneyInput("100", "JPY"), "100");
    assert.equal(parseMoneyInput("100.5", "JPY"), null);
  });

  test("rejects what isn't an amount", () => {
    ["", " ", "-1", "1e3", "abc", "1.", ".5", "1.2.3"].forEach((text) => {
      assert.equal(parseMoneyInput(text, "USD"), null, text);
    });
  });

  test("keeps every digit of an amount that a number couldn't hold", () => {
    assert.equal(parseMoneyInput("12345678901234567890.5", "USD"), "12345678901234567890.50");
  });
});

describe("formatMoney", () => {
  test("keeps every digit of a large amount", () => {
    assert.equal(
      formatMoney({ amount: "12345678901234567890.99", currency: "USD" }),
      "$12,345,678,901,234,567,890.99",
    );
  });

  test("follows the chosen language", async () => {
    await i18n.changeLanguage("es");

    assert.equal(formatMoney({ amount: "45.00", currency: "USD" }), "45,00 US$");
  });
});

describe("formatMoneyInput", () => {
  test("can be read back by parseMoneyInput, in either language", async () => {
    const money = { amount: "1234567.50", currency: "USD" };

    assert.equal(formatMoneyInput(money), "1234567.50");
    await i18n.changeLanguage("es");
    assert.equal(formatMoneyInput(money), "1234567,50");
    assert.equal(parseMoneyInput(formatMoneyInput(money), "USD"), "1234567.50");
  });
});
