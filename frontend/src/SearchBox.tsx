import { useEffect, useState } from "react";
import { useTranslation } from "react-i18next";

// Long enough that a list isn't searched again for every letter typed
const SEARCH_DELAY_MS = 300;

/** How the shop's header styles a search box, which a page without a list to search uses for a plain one */
export const SEARCH_INPUT =
  "w-full border-0 border-b border-solid border-line bg-transparent px-0 py-2 font-sans text-ink placeholder:text-muted focus:border-ink focus:outline-none";

/**
 * A box for finding products, which passes what's typed to `onSearch` once typing pauses, starting
 * from `initial`. A `compact` one, as the shop's header has, keeps its label for screen readers
 * and shows a hint.
 */
export function SearchBox({
  onSearch,
  initial = "",
  compact = false,
}: {
  onSearch: (query: string) => void;
  initial?: string;
  compact?: boolean;
}) {
  const { t } = useTranslation();
  const [text, setText] = useState(initial);

  useEffect(() => {
    const timer = setTimeout(() => onSearch(text), SEARCH_DELAY_MS);
    return () => clearTimeout(timer);
  }, [text]);

  if (compact) {
    return (
      <div role="search">
        <label className="block">
          <span className="sr-only">{t("products.search")}</span>
          <input
            type="search"
            value={text}
            placeholder={t("products.searchHint")}
            className={SEARCH_INPUT}
            onChange={(event) => setText(event.target.value)}
          />
        </label>
      </div>
    );
  }

  return (
    <div className="search-box" role="search">
      <label>
        {t("products.search")}
        <input type="search" value={text} onChange={(event) => setText(event.target.value)} />
      </label>
    </div>
  );
}
