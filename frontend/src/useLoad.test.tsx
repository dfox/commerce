import { afterEach, describe, test } from "node:test";
import assert from "node:assert/strict";
import { act, cleanup, renderHook, waitFor } from "@testing-library/react";
import { useLoad } from "./useLoad";

afterEach(cleanup);

/** A read that ends when the test says, so a test can choose the order reads arrive in */
function pending<T>() {
  let resolve: (value: T) => void = () => {};
  const promise = new Promise<T>((settle) => {
    resolve = settle;
  });
  return { promise, resolve };
}

describe("useLoad", () => {
  test("reloads what the page depends on now, not what it did when the action began", async () => {
    const asked: string[] = [];
    const { result, rerender } = renderHook(
      ({ id }) => useLoad(async () => (asked.push(id), id), [id]),
      { initialProps: { id: "a" } },
    );
    await waitFor(() => assert.deepEqual(result.current.state, { status: "loaded", value: "a" }));
    // The action began while "a" showed, and the page moved on to "b" before it reloaded
    const reloadFromBefore = result.current.reload;
    rerender({ id: "b" });
    await waitFor(() => assert.deepEqual(result.current.state, { status: "loaded", value: "b" }));

    await act(() => reloadFromBefore());

    assert.deepEqual(result.current.state, { status: "loaded", value: "b" });
    assert.deepEqual(asked, ["a", "b", "b"]);
  });

  test("a read that arrives after a newer one doesn't replace it", async () => {
    const reads = [pending<string>(), pending<string>()];
    let next = 0;
    const { result } = renderHook(() => useLoad(() => reads[next++].promise, []));

    // The first read is the page opening, and the second a reload that overtakes it
    let reloaded: Promise<void> = Promise.resolve();
    act(() => {
      reloaded = result.current.reload();
    });
    await act(async () => {
      reads[1].resolve("newer");
      await reloaded;
    });
    await act(async () => reads[0].resolve("older"));

    assert.deepEqual(result.current.state, { status: "loaded", value: "newer" });
  });
});
