import i18n from "../../i18n";
import { formatMoney } from "../../money";
import type { ProductChange } from "./types";

/**
 * One line saying what changed. A description can be long, and the new one is already showing,
 * so it's only said to have changed.
 */
export function describeChange(change: ProductChange): string {
  switch (change.type) {
    case "PRICE_CHANGED":
      return i18n.t("cart.changes.price", { from: formatMoney(change.from), to: formatMoney(change.to) });
    case "NAME_CHANGED":
      return i18n.t("cart.changes.name", { from: change.from, to: change.to });
    case "DESCRIPTION_CHANGED":
      return i18n.t("cart.changes.description");
  }
}
