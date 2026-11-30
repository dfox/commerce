import { useState } from "react";
import { useTranslation } from "react-i18next";
import { ActionButton } from "../../ui/ActionButton";
import { shownValues, togglePick } from "./facets";
import type { FacetsState } from "./useFacets";
import type { Picked } from "./types";

/**
 * The attributes the products found can be narrowed by, each a section that opens and closes, with
 * how many products have each value. The server counts each attribute as if nothing were picked
 * for it, so a count says what picking that value too would give. A section shows its most common
 * values until the shopper asks for them all, since some attributes have many. A `hidden` panel
 * stays mounted, so its sections are as the shopper left them when it shows again.
 */
export function FacetPanel({
  state,
  hidden,
  picked,
  onChange,
}: {
  state: FacetsState;
  hidden: boolean;
  picked: Picked;
  onChange: (picked: Picked) => void;
}) {
  const { t } = useTranslation();
  // The sections the shopper opened or closed. Any other is open only if something in it is picked.
  const [opened, setOpened] = useState<ReadonlyMap<string, boolean>>(new Map());
  // The sections showing every value, rather than the most common
  const [showingAll, setShowingAll] = useState<ReadonlySet<string>>(new Set());

  if (hidden || state.status !== "loaded" || state.facets.length === 0) {
    return null;
  }

  return (
    <aside
      className="grid grid-cols-[repeat(auto-fill,minmax(12rem,1fr))] items-start gap-x-6 @3xl:block @3xl:w-52 @3xl:flex-none"
      aria-label={t("facets.title")}
    >
      {state.facets.map((facet) => {
        const { attributeId } = facet;
        const isOpen = opened.get(attributeId) ?? facet.values.some((value) => value.picked);
        const fewer = shownValues(facet.values);
        const showAll = showingAll.has(attributeId);

        return (
          <details
            className="border-x-0 border-t-0 border-b border-solid border-line"
            key={attributeId}
            open={isOpen}
            onToggle={(event) => {
              const open = event.currentTarget.open;
              if (open !== isOpen) {
                setOpened(new Map(opened).set(attributeId, open));
              }
            }}
          >
            <summary className="cursor-pointer py-2 text-sm font-medium">{facet.name}</summary>
            <div className="flex flex-col items-start gap-1 pb-3" role="group" aria-label={facet.name}>
              {(showAll ? facet.values : fewer).map(({ value, count, picked: isPicked }) => (
                <label key={value} className="flex w-full cursor-pointer items-center gap-2 text-sm">
                  <input
                    className="accent-ink"
                    type="checkbox"
                    checked={isPicked}
                    onChange={() => {
                      // Keeps the section open once nothing in it is picked, since the shopper is in it
                      setOpened(new Map(opened).set(attributeId, true));
                      onChange(togglePick(picked, attributeId, value));
                    }}
                  />
                  <span>{value}</span>
                  <span className="ml-auto text-xs text-muted" aria-hidden="true">
                    {count}
                  </span>
                  <span className="sr-only">{t("facets.count", { count })}</span>
                </label>
              ))}
              {fewer.length < facet.values.length && (
                <ActionButton
                  variant="quiet"
                  aria-expanded={showAll}
                  onClick={() => {
                    const next = new Set(showingAll);
                    if (showAll) {
                      next.delete(attributeId);
                    }
                    else {
                      next.add(attributeId);
                    }
                    setShowingAll(next);
                  }}
                >
                  {showAll ? t("facets.showFewer") : t("facets.showAll", { total: facet.values.length })}
                </ActionButton>
              )}
            </div>
          </details>
        );
      })}
    </aside>
  );
}
