import assert from "node:assert/strict";
import { describe, test } from "node:test";
import { applyEvent, initialPagedList, shownCount, type PagedListState } from "./pagedListState";

// Two items showing, from the read numbered 1, with more after them
const shown: PagedListState<string> = { list: { status: "loaded", items: ["a", "b"], next: "b" }, loadingMore: false, latest: 1 };

describe("applyEvent", () => {
  test("shows the list read", () => {
    const started = applyEvent(initialPagedList, { type: "LoadStarted", load: 1 });

    assert.deepEqual(applyEvent(started, { type: "ListLoaded", load: 1, page: { items: ["a"], next: null } }).list, {
      status: "loaded",
      items: ["a"],
      next: null,
    });
  });

  test("shows only the list from the read that began last, whichever finishes first", () => {
    const both = applyEvent(applyEvent(shown, { type: "LoadStarted", load: 2 }), { type: "LoadStarted", load: 3 });
    const newest = applyEvent(both, { type: "ListLoaded", load: 3, page: { items: ["c"], next: null } });

    assert.deepEqual(applyEvent(newest, { type: "ListLoaded", load: 2, page: { items: ["x"], next: null } }), newest);
  });

  test("adds the next page to the end of the list", () => {
    const state = applyEvent(shown, { type: "MoreLoaded", load: 1, page: { items: ["c"], next: null } });

    assert.deepEqual(state.list, { status: "loaded", items: ["a", "b", "c"], next: null });
  });

  test("drops a page asked for before the list was read again, since it follows the old list", () => {
    const reread = applyEvent(shown, { type: "LoadStarted", load: 2 });

    assert.deepEqual(applyEvent(reread, { type: "MoreLoaded", load: 1, page: { items: ["c"], next: null } }), reread);
  });

  test("says more are loading from when they're asked for until they arrive or fail", () => {
    const asked = applyEvent(shown, { type: "MoreStarted" });

    assert.equal(asked.loadingMore, true);
    assert.equal(applyEvent(asked, { type: "MoreEnded" }).loadingMore, false);
  });

  test("shows why the list couldn't be read", () => {
    assert.deepEqual(applyEvent(shown, { type: "LoadFailed", message: "Could not load" }).list, { status: "error", message: "Could not load" });
  });
});

describe("shownCount", () => {
  test("counts the items showing, which reading the list again reads back to", () => {
    assert.equal(shownCount(shown), 2);
  });

  test("counts none before the list has loaded", () => {
    assert.equal(shownCount(initialPagedList), 0);
  });
});
