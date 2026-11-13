import { useEffect, useState } from "react";
import { useTranslation } from "react-i18next";

// Long enough that a list isn't searched again for every letter typed
const SEARCH_DELAY_MS = 300;

/** A box for finding products, which passes what's typed to `onSearch` once typing pauses */
export function SearchBox({ onSearch }: { onSearch: (query: string) => void }) {
  const { t } = useTranslation();
  const [text, setText] = useState("");

  useEffect(() => {
    const timer = setTimeout(() => onSearch(text), SEARCH_DELAY_MS);
    return () => clearTimeout(timer);
  }, [text]);

  return (
    <div className="search-box" role="search">
      <label>
        {t("products.search")}
        <input type="search" value={text} onChange={(event) => setText(event.target.value)} />
      </label>
    </div>
  );
}
