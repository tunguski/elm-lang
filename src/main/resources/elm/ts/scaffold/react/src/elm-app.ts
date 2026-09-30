// Entry point, generated from the Elm module __ROOT_MODULE__.

import { mount } from "@/elm/Browser";
import { unit } from "@/elm/Kernel";
import * as Root from "__ROOT_MODULE_PATH__";

const container = window.document.getElementById("app");
if (container === null) {
  throw new Error("elm: no #app element to mount into");
}

/** The running program, exposed so the host page and end-to-end tests can drive it. */
export const app = mount(Root.__ROOT_VALUE__, container, unit);

declare global {
  interface Window {
    elmApp: typeof app;
  }
}

window.elmApp = app;
