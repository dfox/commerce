import { useTranslation } from "react-i18next";
import { LanguageSwitcher } from "../ui/LanguageSwitcher";
import { MiniCart } from "../sales/cart/MiniCart";
import { SignInLink } from "../sales/shopper/SignInLink";
import { SEARCH_INPUT, SearchBox } from "../catalog/search/SearchBox";
import type { Added } from "../sales/cart/useAdded";
import type { CartState } from "../sales/cart/cartState";
import type { Checkout } from "../sales/checkout/types";

const LINK = "text-ink no-underline hover:text-accent";

/**
 * The shop's header, which stays at the top as the page scrolls: its name, the search, and the
 * mini cart. On the home page, the list follows what's typed, through `onSearch`. Any other page
 * has no list to show, so its search opens the home page's list of what matches.
 */
export function ShopHeader({
  onSearch,
  initialQuery = "",
  cart,
  checkout,
  canCheckout,
  added = null,
  onCheckout,
}: {
  onSearch?: (query: string) => void;
  // What the home page's list was searched for when it opened
  initialQuery?: string;
  cart: CartState;
  checkout: Checkout | null;
  canCheckout: boolean;
  // What was last added, which the mini cart shows for a moment
  added?: Added | null;
  onCheckout: () => void;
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
            <SearchBox onSearch={onSearch} initial={initialQuery} hint={t("products.searchHint")} />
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
          <SignInLink />
          <LanguageSwitcher />
          <MiniCart cart={cart} checkout={checkout} canCheckout={canCheckout} added={added} onCheckout={onCheckout} />
        </nav>
      </div>
    </header>
  );
}
