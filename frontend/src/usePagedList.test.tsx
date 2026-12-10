import { afterEach, describe, test } from "node:test";
import assert from "node:assert/strict";
import { act, cleanup, renderHook, waitFor } from "@testing-library/react";
import { usePagedList } from "./usePagedList";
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

describe("usePagedList", () => {
  test("a reload asked for before more was shown reads as far as the list shows when it runs", async () => {
    const { result } = renderHook(() => usePagedList(fetchPage, 0, ignore));
    await waitFor(() => assert.equal(result.current.state.status === "loaded" && result.current.state.items.length, 2));
    // An action began with one page showing, and "Show more" was pressed while it ran
    const reloadFromBefore = result.current.reload;
    act(() => result.current.showMore());
    await waitFor(() => assert.equal(result.current.state.status === "loaded" && result.current.state.items.length, 4));

    await act(() => reloadFromBefore());

    assert.deepEqual(result.current.state, { status: "loaded", items: [1, 2, 3, 4], next: "third" });
  });
});
