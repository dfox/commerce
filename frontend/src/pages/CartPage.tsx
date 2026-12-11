import { useEffect, useState } from "react";
import { useTranslation } from "react-i18next";
import { ActionButton } from "../ui/ActionButton";
import { CartItems } from "../sales/cart/CartItems";
import { CheckoutPanel, CheckoutTotal } from "../sales/checkout/CheckoutPanel";
import { withCheckoutPrices } from "../sales/checkout/checkout";
import { ErrorBands, useErrorBands } from "../ui/ErrorBands";
import { ShopHeader } from "./ShopHeader";
import { useShopperCart } from "../sales/cart/useShopperCart";

/**
 * The whole cart, at `cart.html`: each item, with what's changed about it since it was added and
 * its quantity, and the cart's total with the checkout, whose timer and payment are here. Every
 * action reloads the cart and its checkout, whether or not it worked.
 */
export function CartPage() {
  const { t } = useTranslation();
  const { errors, showError, dismissError } = useErrorBands();
  const shopper = useShopperCart(showError);
  const { cart, checkout, updating, canChange } = shopper;
  const [notice, setNotice] = useState<string | null>(null);

  useEffect(() => {
    document.title = t("cart.title");
  }, [t]);

  // A notice is about the action before, so the next one clears it
  function act(command: () => Promise<boolean>): Promise<boolean> {
    setNotice(null);
    return command();
  }

  async function placeOrder(paymentMethod: string) {
    if (await act(() => shopper.completeCheckout(paymentMethod))) {
      setNotice(t("checkout.orderPlaced"));
    }
  }

  // Clocks can differ, so the server decides whether the checkout has really expired. If an
  // action is running, it will reload when it finishes.
  async function onExpired() {
    if (updating) {
      return;
    }
    try {
      if ((await shopper.reload()) === null) {
        setNotice(t("checkout.expired"));
      }
    } catch (error) {
      showError((error as Error).message);
    }
  }

  return (
    <>
      <ErrorBands errors={errors} onDismiss={dismissError} />
      <ShopHeader
        cart={cart}
        checkout={checkout}
        canCheckout={canChange}
        onCheckout={() => void act(shopper.startCheckout)}
      />
      <main className="mx-auto block h-auto max-w-7xl px-4 py-8 sm:px-6">
        <h1 className="mx-0 mt-0 mb-6 text-3xl font-semibold md:text-5xl">{t("cart.title")}</h1>
        {/* In the page from the start, so that a notice added to it is announced */}
        <p role="status" className="mx-0 mt-0 mb-6 empty:hidden">
          {notice && (
            <>
              {notice} <a href="/" className="text-ink">{t("cartPage.continueShopping")}</a>
            </>
          )}
        </p>
        {cart.status === "loading" && <p>{t("loading")}</p>}
        {cart.status === "error" && <p>{cart.message}</p>}
        {cart.status === "loaded" && (
          <div className="grid grid-cols-1 gap-12 lg:grid-cols-[minmax(0,1fr)_24rem]">
            <CartItems
              items={withCheckoutPrices(cart.cart.items, checkout)}
              canUpdate={canChange}
              onIncrease={(item) => void act(() => shopper.addItem(item.productId))}
              onDecrease={(item) => void act(() => shopper.setQuantity(item.productId, item.quantity - 1))}
              onRemove={(item) => void act(() => shopper.removeItem(item.productId))}
              onAcknowledge={(item) => void act(() => shopper.acknowledgeChanges(item))}
            />
            <aside className="flex flex-col gap-5 self-start bg-surface p-8 lg:sticky lg:top-28">
              <h2 className="m-0 text-xs font-medium uppercase tracking-widest text-muted">{t("cartPage.summary")}</h2>
              {checkout === null && cart.cart.items.length > 0 && (
                <>
                  <CheckoutTotal total={cart.cart.total} />
                  <ActionButton variant="primary" disabled={!canChange} onClick={() => void act(shopper.startCheckout)}>
                    {t("checkout.start")}
                  </ActionButton>
                </>
              )}
              {checkout === null && cart.cart.items.length === 0 && (
                <a href="/" className="text-ink">{t("cartPage.continueShopping")}</a>
              )}
              {checkout !== null && (
                <CheckoutPanel
                  key={checkout.id}
                  checkout={checkout}
                  disabled={updating}
                  onExpired={onExpired}
                  onPlaceOrder={(paymentMethod) => void placeOrder(paymentMethod)}
                  onCancel={() => void act(shopper.cancelCheckout)}
                />
              )}
            </aside>
          </div>
        )}
      </main>
    </>
  );
}
