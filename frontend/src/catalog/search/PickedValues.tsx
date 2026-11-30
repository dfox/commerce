import { useEffect, useRef } from "react";
import { useTranslation } from "react-i18next";
import { ActionButton } from "../../ui/ActionButton";
import { pickedKey, togglePick } from "./facets";
import type { Facet, Picked } from "./types";

/**
 * What's narrowing the list, above it, each pick with a button that unpicks it, so a pick in a
 * closed section is still in view. A pick shows its value alone until its attribute's name is
 * read. Unpicking removes the button, so focus moves to the next pick, or the one before, or to
 * this group once nothing's left.
 */
export function PickedValues({
  facets,
  picked,
  onChange,
}: {
  facets: Facet[];
  picked: Picked;
  onChange: (picked: Picked) => void;
}) {
  const { t } = useTranslation();
  const groupRef = useRef<HTMLDivElement>(null);
  // Where among the picks the one that focus should move to is, once the picks have changed
  const focusAt = useRef<number | null>(null);
  const key = pickedKey(picked);

  useEffect(() => {
    if (focusAt.current === null) {
      return;
    }
    const buttons = groupRef.current?.querySelectorAll<HTMLButtonElement>(".unpick") ?? [];
    const target = buttons[Math.min(focusAt.current, buttons.length - 1)] ?? groupRef.current;
    target?.focus();
    focusAt.current = null;
  }, [key]);

  return (
    <div ref={groupRef} className="flex flex-wrap items-center gap-3 empty:hidden" tabIndex={-1} role="group" aria-label={t("facets.picked")}>
      {picked.length > 0 && (
        <>
          <ul className="flex flex-wrap gap-2">
            {picked.map(({ attributeId, value }, index) => {
              const name = facets.find((facet) => facet.attributeId === attributeId)?.name;
              const label = name === undefined ? value : t("facets.pick", { name, value });

              return (
                <li key={`${attributeId}:${value}`} className="flex items-center gap-1 border border-solid border-line py-0.5 pr-1 pl-2 text-sm">
                  {label}
                  <ActionButton
                    // Found by this class to move focus when one is unpicked
                    className="unpick cursor-pointer px-1 text-base text-muted hover:text-ink"
                    aria-label={t("facets.unpick", { label })}
                    onClick={() => {
                      focusAt.current = index;
                      onChange(togglePick(picked, attributeId, value));
                    }}
                  >
                    ×
                  </ActionButton>
                </li>
              );
            })}
          </ul>
          <ActionButton
            variant="quiet"
            onClick={() => {
              focusAt.current = 0;
              onChange([]);
            }}
          >
            {t("facets.clear")}
          </ActionButton>
        </>
      )}
    </div>
  );
}
