import { afterEach, describe, test } from "node:test";
import assert from "node:assert/strict";
import { cleanup, fireEvent, render, screen } from "@testing-library/react";
import { PhotoControls } from "./PhotoControls";
import type { AdminProduct } from "../product/types";

afterEach(cleanup);

const lamp: AdminProduct = {
  id: "lamp",
  version: 1,
  sku: "LAMP-1",
  name: "Lamp",
  description: "A lamp",
  translations: { en: { name: "Lamp", description: "A lamp" } },
  attributes: [],
  price: { amount: "10.00", currency: "USD" },
  stock: { onHand: 0, reserved: 0, available: 0 },
  photos: [],
  familyId: null,
};

const photo = new File(["photo"], "lamp.jpg", { type: "image/jpeg" });

function choose(file: File) {
  fireEvent.change(screen.getByLabelText("Add a photo (JPEG, PNG or WebP)"), { target: { files: [file] } });
}

describe("PhotoControls", () => {
  test("a photo chosen while another change saves isn't added, says why, and can be chosen again", () => {
    let runs = 0;
    const run = async () => {
      runs += 1;
    };
    const { rerender } = render(<PhotoControls product={lamp} disabled={true} run={run} />);

    choose(photo);

    assert.equal(runs, 0);
    screen.getByText("Another change was saving, so the photo wasn't added. Choose it again.");

    rerender(<PhotoControls product={lamp} disabled={false} run={run} />);
    choose(photo);

    assert.equal(runs, 1);
    assert.equal(screen.queryByRole("status"), null);
  });
});
