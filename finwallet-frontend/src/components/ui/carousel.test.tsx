import { render } from "@testing-library/react";
import { expect, it, vi } from "vitest";
import { Carousel } from "./carousel";

const api = vi.hoisted(() => ({
  on: vi.fn(),
  off: vi.fn(),
  canScrollPrev: vi.fn(() => false),
  canScrollNext: vi.fn(() => true),
}));

vi.mock("embla-carousel-react", () => ({
  default: () => [() => undefined, api],
}));

it("removes both carousel listeners with the original callbacks on unmount", () => {
  const { unmount } = render(<Carousel />);
  expect(api.on.mock.calls.map(([event]) => event)).toEqual(["reInit", "select"]);
  unmount();
  expect(api.off.mock.calls).toEqual(api.on.mock.calls);
});
