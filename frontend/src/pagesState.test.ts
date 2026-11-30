import assert from "node:assert/strict";
import { describe, test } from "node:test";
import { applyEvent, initialPaging, nextStarts, previousStarts, type Paging } from "./pagesState";

// The second page, which ends at "b2", after the first, which ended at "a2"
const second: Paging<string> = {
  page: { status: "loaded", items: ["b1", "b2"], next: "b2", number: 2 },
  starts: [null, "a2"],
  turning: false,
  latest: 2,
};

describe("applyEvent", () => {
  test("shows the page loaded, numbered by how many pages lead to it", () => {
    const started = applyEvent(initialPaging, { type: "LoadStarted", load: 1 });
    const state = applyEvent(started, { type: "PageLoaded", load: 1, page: { items: ["a1"], next: "a1" }, starts: [null] });

    assert.deepEqual(state.page, { status: "loaded", items: ["a1"], next: "a1", number: 1 });
    assert.deepEqual(state.starts, [null]);
  });

  test("shows only the page from the load that began last, whichever finishes first", () => {
    const both = applyEvent(applyEvent(second, { type: "LoadStarted", load: 3 }), { type: "LoadStarted", load: 4 });
    const newest = applyEvent(both, { type: "PageLoaded", load: 4, page: { items: ["c1"], next: null }, starts: [null, "a2", "b2"] });

    assert.deepEqual(applyEvent(newest, { type: "PageLoaded", load: 3, page: { items: ["x"], next: null }, starts: [null] }), newest);
  });

  test("keeps where the pages start when a later one has emptied and the one before is shown", () => {
    const started = applyEvent(second, { type: "LoadStarted", load: 3 });
    const state = applyEvent(started, { type: "PageLoaded", load: 3, page: { items: ["a1"], next: "a1" }, starts: [null] });

    assert.equal(state.page.status === "loaded" && state.page.number, 1);
    assert.deepEqual(state.starts, [null]);
  });

  test("shows why the list couldn't be read", () => {
    assert.deepEqual(applyEvent(second, { type: "LoadFailed", message: "Could not load" }).page, { status: "error", message: "Could not load" });
  });
});

describe("nextStarts", () => {
  test("adds where the next page starts to the way back", () => {
    assert.deepEqual(nextStarts(second), [null, "a2", "b2"]);
  });

  test("gives none on the last page", () => {
    assert.equal(nextStarts({ ...second, page: { status: "loaded", items: ["b1"], next: null, number: 2 } }), null);
  });

  test("gives none while a page is turning, so one press turns one page", () => {
    assert.equal(nextStarts({ ...second, turning: true }), null);
  });
});

describe("previousStarts", () => {
  test("drops where the page showing starts", () => {
    assert.deepEqual(previousStarts(second), [null]);
  });

  test("gives none on the first page", () => {
    assert.equal(previousStarts({ ...second, starts: [null] }), null);
  });

  test("gives none while a page is turning", () => {
    assert.equal(previousStarts({ ...second, turning: true }), null);
  });
});
