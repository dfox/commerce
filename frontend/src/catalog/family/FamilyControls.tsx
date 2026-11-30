import { useState } from "react";
import { useTranslation } from "react-i18next";
import i18n from "../../i18n";
import { HEADING, PANEL } from "../../ui/ui";
import type { AdminFamily, FamilyProductSource } from "./types";
import { fetchFamily } from "./adminFamilyApi";
import { fetchEveryAttribute } from "../attribute/attributeApi";
import { loading, type LoadState } from "../../loadState";
import { useLoad } from "../../useLoad";
import type { RunAction } from "../../useAction";
import { MakeVariants } from "./MakeVariants";
import { FamilyProducts } from "./FamilyProducts";
import { AddVariant } from "./AddVariant";
import { FamilyAttributes } from "./FamilyAttributes";
import { FamilyText } from "./FamilyText";

/**
 * A product's family: a form that makes one from it, or if it's in one, the family's text, what
 * its products differ by, the products, and a form for another. As elsewhere, every change is made
 * from the version showing and the family is read again after it, whether or not it worked.
 */
export function FamilyControls({
  product,
  disabled,
  run,
  onError,
  onEdit,
}: {
  product: FamilyProductSource;
  disabled: boolean;
  run: RunAction;
  onError: (message: string) => void;
  onEdit: (productId: string) => void;
}) {
  const { t } = useTranslation();
  const { familyId } = product;
  const everyAttribute = useLoad(fetchEveryAttribute, [i18n.language], onError).state;
  const attributes = everyAttribute.status === "loaded" ? everyAttribute.value : [];
  const [reloads, setReloads] = useState(0);
  // Read again when the product changes too, since its name and values are the family's as well.
  // A product in no family has none to read.
  const read = useLoad(
    (signal) => (familyId === null ? Promise.resolve(null) : fetchFamily(familyId, signal)),
    [familyId, product.version, reloads, i18n.language],
  ).state;
  // A product that has just joined a family shows it loading until it's read
  const state: LoadState<AdminFamily> =
    read.status !== "loaded" ? read : read.value === null ? loading : { status: "loaded", value: read.value };

  const change: RunAction = async (action) => {
    await run(action);
    setReloads((count) => count + 1);
  };

  return (
    <div className={PANEL}>
      <h3 className={HEADING}>{t("admin.family")}</h3>
      {familyId === null && <MakeVariants product={product} attributes={attributes} disabled={disabled} run={run} />}
      {familyId !== null && state.status === "loading" && <p className="m-0">{t("loading")}</p>}
      {familyId !== null && state.status === "error" && <p className="m-0">{state.message}</p>}
      {familyId !== null && state.status === "loaded" && (
        <>
          <FamilyProducts
            family={state.value}
            productId={product.id}
            disabled={disabled}
            run={change}
            onEdit={onEdit}
          />
          {/* Keyed so that each form starts again from a family that has changed */}
          <AddVariant
            key={`variant-${state.value.version}`}
            family={state.value}
            product={product}
            disabled={disabled}
            run={change}
          />
          <FamilyAttributes
            key={`attributes-${state.value.version}`}
            family={state.value}
            attributes={attributes}
            disabled={disabled}
            run={change}
          />
          <FamilyText key={`text-${state.value.version}`} family={state.value} disabled={disabled} run={change} />
        </>
      )}
    </div>
  );
}
