import { useState } from "react";

/** Whether the part of the page saved under `key` was collapsed, which it isn't if storage can't be read */
export function savedCollapsed(key: string): boolean {
  try {
    return localStorage.getItem(key) === "true";
  } catch {
    return false;
  }
}

/**
 * Whether a part of the page is collapsed, kept in this browser so it stays as the shopper left it.
 * It's kept in memory too, so it still works for this page when storage can't be used.
 */
export function useCollapsed(key: string): [boolean, (collapsed: boolean) => void] {
  const [collapsed, setCollapsed] = useState(() => savedCollapsed(key));

  function save(value: boolean) {
    setCollapsed(value);
    try {
      localStorage.setItem(key, String(value));
    } catch {
      // It just won't outlast this page
    }
  }

  return [collapsed, save];
}
