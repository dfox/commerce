import { useEffect, useRef, type RefObject } from "react";
import { useTranslation } from "react-i18next";
import { ActionButton } from "./ActionButton";
import type { Pages } from "../usePages";

/**
 * Turns the pages of `pages`, below the list. The buttons stay in place, so focus stays on the
 * one pressed, and the new page number is announced. Once a page turned this way shows, `top` is
 * scrolled into view, since the user was reading the end of the page before.
 */
export function Pager<T>({ pages, label, top }: { pages: Pages<T>; label: string; top: RefObject<HTMLElement | null> }) {
  const { t } = useTranslation();
  const turned = useRef(false);
  const { state } = pages;
  const number = state.status === "loaded" ? state.number : null;

  useEffect(() => {
    if (turned.current) {
      turned.current = false;
      top.current?.scrollIntoView({ block: "nearest" });
    }
  }, [number]);

  // One page needs no pager
  if (state.status !== "loaded" || (state.number === 1 && state.next === null)) {
    return null;
  }
  return (
    <nav className="mt-10 flex items-center justify-center gap-6" aria-label={label}>
      <ActionButton
        variant="small"
        disabled={state.number === 1 || pages.turning}
        onClick={() => {
          turned.current = true;
          pages.previous();
        }}
      >
        {t("paging.previous")}
      </ActionButton>
      <span role="status" className="text-sm text-muted">{t("paging.page", { number: state.number })}</span>
      <ActionButton
        variant="small"
        disabled={state.next === null || pages.turning}
        onClick={() => {
          turned.current = true;
          pages.next();
        }}
      >
        {t("paging.next")}
      </ActionButton>
    </nav>
  );
}
