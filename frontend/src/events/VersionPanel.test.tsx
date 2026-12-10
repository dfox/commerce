import { afterEach, describe, test } from "node:test";
import assert from "node:assert/strict";
import { useState } from "react";
import { cleanup, render, screen, waitFor } from "@testing-library/react";
import { VersionPanel } from "./VersionPanel";

const realFetch = globalThis.fetch;

afterEach(() => {
  cleanup();
  globalThis.fetch = realFetch;
});

/** The entity log as it uses the panel: a new target each render, and an error band that renders it again */
function EntityLog() {
  const [errors, setErrors] = useState<string[]>([]);
  return (
    <>
      <VersionPanel target={{ kind: "orders", id: "order-1" }} version={3} reloads={0} onError={(message) => setErrors((shown) => [...shown, message])} />
      <p>{`${errors.length} errors`}</p>
    </>
  );
}

describe("VersionPanel", () => {
  test("a version that fails to load is asked for once, though showing the error renders the page again", async () => {
    let asked = 0;
    globalThis.fetch = async () => {
      asked += 1;
      return new Response("Down", { status: 500 });
    };

    render(<EntityLog />);
    await waitFor(() => screen.getByText("1 errors"));
    // Long enough for a loop of loads to have asked again many times
    await new Promise((resolve) => setTimeout(resolve, 200));

    assert.equal(asked, 1);
  });
});
