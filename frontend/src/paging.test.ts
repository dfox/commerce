import assert from "node:assert/strict";
import { describe, test } from "node:test";
import { loadPageAt, loadPages, pagePath } from "./paging";
import type { Page } from "./types";

// Pages of two of [items], with each cursor being the last item of the page before
function pagesOf(items: number[]): { fetchPage: (after: string | null) => Promise<Page<number>>; asked: (string | null)[] } {
  const asked: (string | null)[] = [];
  const fetchPage = async (after: string | null) => {
    asked.push(after);
    const start = after === null ? 0 : items.indexOf(Number(after)) + 1;
    const page = items.slice(start, start + 2);
    return { items: page, next: start + 2 < items.length ? String(page[page.length - 1]) : null };
  };
  return { fetchPage, asked };
}

describe("pagePath", () => {
  test("asks for the first page with no cursor", () => {
    assert.equal(pagePath("/products", null), "/products");
  });

  test("passes the cursor on as it is, escaped for the URL", () => {
    assert.equal(pagePath("/admin/orders", "a+b/c="), "/admin/orders?after=a%2Bb%2Fc%3D");
  });

  test("asks for only what the query finds, with the cursor after it", () => {
    assert.equal(pagePath("/products", "abc", "desk lamp"), "/products?q=desk+lamp&after=abc");
  });

  test("escapes the query, since it's whatever was typed", () => {
    assert.equal(pagePath("/products", null, "lamp & shade?"), "/products?q=lamp+%26+shade%3F");
  });

  test("leaves out a blank query, which finds every product", () => {
    assert.equal(pagePath("/products", null, "   "), "/products");
  });

  test("repeats each extra parameter, in order, before the cursor", () => {
    assert.equal(
      pagePath("/products", "abc", "", [["attribute", "id-1:Blue"], ["attribute", "id-1:Red"]]),
      "/products?attribute=id-1%3ABlue&attribute=id-1%3ARed&after=abc",
    );
  });
});

describe("loadPages", () => {
  test("reads only the first page when nothing more was showing", async () => {
    const { fetchPage, asked } = pagesOf([1, 2, 3, 4, 5]);

    assert.deepEqual(await loadPages(fetchPage, 0), { items: [1, 2], next: "2" });
    assert.deepEqual(asked, [null]);
  });

  test("reads on until it has as many items as were showing", async () => {
    const { fetchPage, asked } = pagesOf([1, 2, 3, 4, 5]);

    assert.deepEqual(await loadPages(fetchPage, 3), { items: [1, 2, 3, 4], next: "4" });
    assert.deepEqual(asked, [null, "2"]);
  });

  test("stops at the last page, even if fewer items are left than were showing", async () => {
    const { fetchPage } = pagesOf([1, 2, 3]);

    assert.deepEqual(await loadPages(fetchPage, 10), { items: [1, 2, 3], next: null });
  });
});

describe("loadPageAt", () => {
  test("reads the page that starts after the last cursor", async () => {
    const { fetchPage, asked } = pagesOf([1, 2, 3, 4, 5]);

    assert.deepEqual(await loadPageAt(fetchPage, [null, "2"]), {
      page: { items: [3, 4], next: "4" },
      starts: [null, "2"],
    });
    assert.deepEqual(asked, ["2"]);
  });

  test("goes back a page when a later one has emptied", async () => {
    const { fetchPage } = pagesOf([1, 2, 3, 4]);

    assert.deepEqual(await loadPageAt(fetchPage, [null, "2", "4"]), {
      page: { items: [3, 4], next: null },
      starts: [null, "2"],
    });
  });

  test("keeps an empty first page, since the list itself is empty", async () => {
    const { fetchPage } = pagesOf([]);

    assert.deepEqual(await loadPageAt(fetchPage, [null]), { page: { items: [], next: null }, starts: [null] });
  });
});
