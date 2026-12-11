import { useEffect, useRef, useState } from "react";
import { useTranslation } from "react-i18next";
import { ActionButton } from "./ActionButton";
import type { PagedList } from "../usePagedList";

/**
 * Shows the next page of `list`. The button goes once the last page is showing, so if the user
 * asked for that page, focus moves to a note in its place rather than back to the top.
 */
export function ShowMore<T>({ list, label }: { list: PagedList<T>; label: string }) {
  const { t } = useTranslation();
  const [asked, setAsked] = useState(false);
  const endRef = useRef<HTMLParagraphElement>(null);
  const atEnd = list.state.status === "loaded" && list.state.next === null;

  useEffect(() => {
    if (asked && atEnd) {
      endRef.current?.focus();
    }
  }, [asked, atEnd]);

  if (list.state.status !== "loaded") {
    return null;
  }
  if (atEnd) {
    return asked ? (
      <p ref={endRef} className="mx-0 mb-0 mt-6 text-center text-sm text-muted" tabIndex={-1} role="status">
        {t("paging.allShown")}
      </p>
    ) : null;
  }
  return (
    <div className="mt-6 flex justify-center">
      <ActionButton
        variant="small"
        disabled={list.loadingMore}
        aria-label={label}
        onClick={() => {
          setAsked(true);
          list.showMore();
        }}
      >
        {list.loadingMore ? t("loading") : t("paging.showMore")}
      </ActionButton>
    </div>
  );
}
