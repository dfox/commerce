/**
 * Matches Page.kt on the server: part of a long list. `next` is passed back as `after` to get the
 * page that follows, and is null on the last page. It's opaque, so it's never read or built here.
 */
export type Page<T> = { items: T[]; next: string | null };

/**
 * `path` asking for the page after `after`, or for the first page if it's null, of only what
 * `query` finds, unless it's blank, and what `extra` narrows it to, such as attribute values
 */
export function pagePath(path: string, after: string | null, query = "", extra: [string, string][] = []): string {
  const params = new URLSearchParams();
  if (query.trim() !== "") {
    params.set("q", query);
  }
  extra.forEach(([name, value]) => params.append(name, value));
  if (after !== null) {
    params.set("after", after);
  }
  const search = params.toString();
  return search === "" ? path : `${path}?${search}`;
}

/**
 * Reads pages from the first until there are at least `count` items or no more pages, so that a
 * list reloaded after an action still shows as many items as it did. The list may have changed
 * in between, so it can end up with a few more or fewer.
 */
export async function loadPages<T>(
  fetchPage: (after: string | null) => Promise<Page<T>>,
  count: number,
): Promise<Page<T>> {
  let page = await fetchPage(null);
  let items = page.items;
  while (items.length < count && page.next !== null) {
    page = await fetchPage(page.next);
    items = [...items, ...page.items];
  }
  return { items, next: page.next };
}

/**
 * Reads the page that starts after the last of `starts`, which are where each page up to it
 * starts, from null for the first. A later page can read empty if the list changed since it was
 * turned to, such as products renamed out of it, so then the page before is read instead.
 * Returns the page with where each page up to it starts.
 */
export async function loadPageAt<T>(
  fetchPage: (after: string | null) => Promise<Page<T>>,
  starts: (string | null)[],
): Promise<{ page: Page<T>; starts: (string | null)[] }> {
  const page = await fetchPage(starts[starts.length - 1] ?? null);
  if (page.items.length === 0 && starts.length > 1) {
    return loadPageAt(fetchPage, starts.slice(0, -1));
  }
  return { page, starts };
}
