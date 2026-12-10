import { afterEach, describe, test } from "node:test";
import assert from "node:assert/strict";
import { act, cleanup, renderHook, waitFor } from "@testing-library/react";
import { usePages } from "./usePages";
import type { Page } from "./types";

afterEach(cleanup);

// A list of five, two to a page, where each page says where the next starts
const PAGES: Record<string, Page<number>> = {
  first: { items: [1, 2], next: "second" },
  second: { items: [3, 4], next: "third" },
  third: { items: [5], next: null },
};

async function fetchPage(after: string | null): Promise<Page<number>> {
  return PAGES[after ?? "first"];
}

function ignore() {}

describe("usePages", () => {
  test("a reload asked for before a page was turned reads the page showing when it runs", async () => {
    const { result } = renderHook(() => usePages(fetchPage, 0, ignore));
    await waitFor(() => assert.equal(result.current.state.status === "loaded" && result.current.state.number, 1));
    // An action began on the first page, and the next was turned to while it ran
    const reloadFromBefore = result.current.reload;
    act(() => result.current.next());
    await waitFor(() => assert.equal(result.current.state.status === "loaded" && result.current.state.number, 2));

    await act(() => reloadFromBefore());

    assert.deepEqual(result.current.state, { status: "loaded", items: [3, 4], next: "third", number: 2 });
  });
});
