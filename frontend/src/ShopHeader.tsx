import { useTranslation } from "react-i18next";
import { LanguageSwitcher } from "./LanguageSwitcher";
import { SearchBox } from "./SearchBox";

/**
 * The shop's header, which stays at the top as the page scrolls: its name, the search, and the
 * cart's count, which `onOpenCart` shows
 */
export function ShopHeader({
  onSearch,
  cartCount,
  onOpenCart,
}: {
  onSearch: (query: string) => void;
  // How many items the cart holds, or null until it has loaded
  cartCount: number | null;
  onOpenCart: () => void;
}) {
  const { t } = useTranslation();

  return (
    <header className="sticky top-0 z-10 border-b border-line bg-canvas/95 backdrop-blur">
      <div className="mx-auto flex max-w-7xl flex-wrap items-center gap-x-10 gap-y-3 px-4 py-4 sm:px-6">
        <h1 className="m-0 text-2xl font-semibold tracking-tight">
          <a href="/" className="text-ink no-underline">{t("appName")}</a>
        </h1>
        <div className="order-last w-full md:order-none md:w-auto md:max-w-md md:flex-1">
          <SearchBox onSearch={onSearch} compact />
        </div>
        <nav aria-label={t("header.nav")} className="ml-auto flex items-center gap-6 text-xs font-medium uppercase tracking-widest">
          <a href="/admin" className="text-ink no-underline hover:text-accent">{t("admin.title")}</a>
          <LanguageSwitcher compact />
          <a
            href="#cart"
            className="text-ink no-underline hover:text-accent"
            onClick={(event) => {
              event.preventDefault();
              onOpenCart();
            }}
          >
            {cartCount === null ? t("header.cartLoading") : t("header.cart", { count: cartCount })}
          </a>
        </nav>
      </div>
    </header>
  );
}
