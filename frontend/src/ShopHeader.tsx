import { useTranslation } from "react-i18next";
import { LanguageSwitcher } from "./LanguageSwitcher";
import { SEARCH_INPUT, SearchBox } from "./SearchBox";

const LINK = "text-ink no-underline hover:text-accent";

/**
 * The shop's header, which stays at the top as the page scrolls: its name, the search, and the
 * cart's count. On the home page, the list follows what's typed, through `onSearch`, and the cart
 * link opens the cart beside it, through `onOpenCart`. Any other page has no list or cart to
 * show, so its search goes to the home page's list, and its cart link to the home page's cart.
 */
export function ShopHeader({
  onSearch,
  initialQuery = "",
  cartCount,
  onOpenCart,
}: {
  onSearch?: (query: string) => void;
  // What the home page's list was searched for when it opened
  initialQuery?: string;
  // How many items the cart holds, or null until it has loaded
  cartCount: number | null;
  onOpenCart?: () => void;
}) {
  const { t } = useTranslation();
  // The home page's main heading is the shop's name, and any other page's is its own
  const Name = onSearch ? "h1" : "p";

  return (
    <header className="sticky top-0 z-10 border-b border-line bg-canvas/95 backdrop-blur">
      <div className="mx-auto flex max-w-7xl flex-wrap items-center gap-x-10 gap-y-3 px-4 py-4 sm:px-6">
        <Name className="m-0 text-2xl font-semibold tracking-tight">
          <a href="/" className="text-ink no-underline">{t("appName")}</a>
        </Name>
        <div className="order-last w-full md:order-none md:w-auto md:max-w-md md:flex-1">
          {onSearch ? (
            <SearchBox onSearch={onSearch} initial={initialQuery} compact />
          ) : (
            // A plain form, so that pressing Enter opens the home page's list of what matches
            <form action="/" role="search">
              <label className="block">
                <span className="sr-only">{t("products.search")}</span>
                <input type="search" name="q" placeholder={t("products.searchHint")} className={SEARCH_INPUT} />
              </label>
            </form>
          )}
        </div>
        <nav aria-label={t("header.nav")} className="ml-auto flex items-center gap-6 text-xs font-medium uppercase tracking-widest">
          <a href="/admin" className={LINK}>{t("admin.title")}</a>
          <LanguageSwitcher compact />
          <a
            href={onOpenCart ? "#cart" : "/#cart"}
            className={LINK}
            onClick={(event) => {
              if (onOpenCart) {
                event.preventDefault();
                onOpenCart();
              }
            }}
          >
            {cartCount === null ? t("header.cartLoading") : t("header.cart", { count: cartCount })}
          </a>
        </nav>
      </div>
    </header>
  );
}
