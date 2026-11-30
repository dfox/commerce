import { useTranslation } from "react-i18next";

/**
 * Why the list is empty, which is announced, since it can follow a search typed a moment ago. A
 * `filtered` list can be empty because of what's picked rather than what's typed.
 */
export function NoProducts({ query, filtered = false }: { query: string; filtered?: boolean }) {
  const { t } = useTranslation();

  return (
    <p role="status">
      {filtered
        ? t("products.noFilteredMatches")
        : query.trim() === ""
          ? t("products.empty")
          : t("products.noMatches", { query: query.trim() })}
    </p>
  );
}
