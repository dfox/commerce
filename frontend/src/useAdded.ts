import { useEffect, useRef, useState } from "react";

// How long the button that was pressed says it worked
const RECENT_MS = 2000;

/** A product that was added to the cart, and when, so that adding it again shows again */
export type Added = { productId: string; at: number };

/**
 * What was last added to the cart, for the panel under the cart button, and the product added in
 * the last two seconds, for the button that added it. A page calls `markAdded` only once an add
 * has worked and the cart has been read again, so what's shown is the server's.
 */
export function useAdded(): { added: Added | null; recentlyAdded: string | null; markAdded: (productId: string) => void } {
  const [added, setAdded] = useState<Added | null>(null);
  const [recentlyAdded, setRecentlyAdded] = useState<string | null>(null);
  const timer = useRef<ReturnType<typeof setTimeout>>(undefined);

  useEffect(() => () => clearTimeout(timer.current), []);

  function markAdded(productId: string) {
    setAdded({ productId, at: Date.now() });
    setRecentlyAdded(productId);
    clearTimeout(timer.current);
    timer.current = setTimeout(() => setRecentlyAdded(null), RECENT_MS);
  }

  return { added, recentlyAdded, markAdded };
}
