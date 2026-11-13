import { useEffect, useRef, useState } from "react";
import { useTranslation } from "react-i18next";
import { ActionButton } from "./ActionButton";
import { fetchFacets, pickedKey, togglePick, type Facet, type Picked } from "./facets";
import i18n from "./i18n";

type FacetsState =
  | { status: "loading" }
  | { status: "error"; message: string }
  | { status: "loaded"; facets: Facet[] };

/**
 * The attributes the products that `query` finds can be narrowed by, each value with how many
 * products have it. The server counts each attribute as if nothing were picked for it, so a count
 * says what picking that value too would give. What was picked shows until the new counts arrive,
 * so the boxes don't jump while they load.
 */
export function FacetPanel({
  query,
  picked,
  onChange,
  onError,
}: {
  query: string;
  picked: Picked;
  onChange: (picked: Picked) => void;
  onError: (message: string) => void;
}) {
  const { t } = useTranslation();
  const [state, setState] = useState<FacetsState>({ status: "loading" });
  const panelRef = useRef<HTMLDivElement>(null);
  const key = pickedKey(picked);

  useEffect(() => {
    const controller = new AbortController();

    fetchFacets(query, picked, controller.signal)
      .then((facets) => setState({ status: "loaded", facets }))
      .catch((error: Error) => {
        if (!controller.signal.aborted) {
          setState({ status: "error", message: error.message });
          onError(error.message);
        }
      });

    return () => controller.abort();
  }, [query, key, i18n.language]);

  if (state.status !== "loaded" || state.facets.length === 0) {
    return null;
  }

  return (
    <div className="facets" ref={panelRef} tabIndex={-1} role="group" aria-label={t("facets.title")}>
      {state.facets.map((facet) => (
        <fieldset key={facet.attributeId}>
          <legend>{facet.name}</legend>
          {facet.values.map(({ value, count, picked: isPicked }) => (
            <label key={value}>
              <input
                type="checkbox"
                checked={isPicked}
                onChange={() => onChange(togglePick(picked, facet.attributeId, value))}
              />
              {t("facets.value", { value, count })}
            </label>
          ))}
        </fieldset>
      ))}
      {picked.length > 0 && (
        <ActionButton
          onClick={() => {
            onChange([]);
            // The button goes once nothing is picked, so focus stays in the panel
            panelRef.current?.focus();
          }}
        >
          {t("facets.clear")}
        </ActionButton>
      )}
    </div>
  );
}
