// Elm's `Browser.Dom`.
//
// Every measurement is a `Task`, not a plain function, because reading layout is an effect: the
// answer depends on when you ask.
//
// Each task below pins its own type arguments. Left to inference, `task(async () => ...)` reads the
// error and success types off the union the body happens to return, which is not the same thing.

import { c1, Result, unit, Unit } from "../Kernel";
import { task, Task } from "../Task";

export type Error = { $: "NotFound"; _: [string] };

export type Viewport = {
  scene: { width: number; height: number };
  viewport: { x: number; y: number; width: number; height: number };
};

export type Element = Viewport & {
  element: { x: number; y: number; width: number; height: number };
};

function notFound<a>(id: string): Result<Error, a> {
  return c1("Err", { $: "NotFound", _: [id] } as Error);
}

function pageViewport(): Viewport {
  return {
    scene: {
      width: window.document.documentElement.scrollWidth,
      height: window.document.documentElement.scrollHeight,
    },
    viewport: {
      x: window.scrollX,
      y: window.scrollY,
      width: window.innerWidth,
      height: window.innerHeight,
    },
  };
}

export const getViewport: Task<never, Viewport> = task<never, Viewport>(async () =>
  c1("Ok", pageViewport()),
);

export function getViewportOf(id: string): Task<Error, Viewport> {
  return task<Error, Viewport>(async () => {
    const el = window.document.getElementById(id);
    if (el === null) {
      return notFound<Viewport>(id);
    }
    return c1("Ok", {
      scene: { width: el.scrollWidth, height: el.scrollHeight },
      viewport: {
        x: el.scrollLeft,
        y: el.scrollTop,
        width: el.clientWidth,
        height: el.clientHeight,
      },
    });
  });
}

export function setViewport<x>(x: number): (y: number) => Task<x, Unit> {
  return (y) =>
    task<x, Unit>(async () => {
      window.scrollTo(x, y);
      return c1("Ok", unit);
    });
}

export function setViewportOf(id: string): (x: number) => (y: number) => Task<Error, Unit> {
  return (x) => (y) =>
    task<Error, Unit>(async () => {
      const el = window.document.getElementById(id);
      if (el === null) {
        return notFound<Unit>(id);
      }
      el.scrollLeft = x;
      el.scrollTop = y;
      return c1("Ok", unit);
    });
}

export function getElement(id: string): Task<Error, Element> {
  return task<Error, Element>(async () => {
    const el = window.document.getElementById(id);
    if (el === null) {
      return notFound<Element>(id);
    }
    const box = el.getBoundingClientRect();
    return c1("Ok", {
      ...pageViewport(),
      // Elm reports the element's position in the *document*, not in the viewport.
      element: {
        x: box.left + window.scrollX,
        y: box.top + window.scrollY,
        width: box.width,
        height: box.height,
      },
    });
  });
}

export function focus(id: string): Task<Error, Unit> {
  return task<Error, Unit>(async () => {
    const el = window.document.getElementById(id);
    if (el === null) {
      return notFound<Unit>(id);
    }
    el.focus();
    return c1("Ok", unit);
  });
}

export function blur(id: string): Task<Error, Unit> {
  return task<Error, Unit>(async () => {
    const el = window.document.getElementById(id);
    if (el === null) {
      return notFound<Unit>(id);
    }
    el.blur();
    return c1("Ok", unit);
  });
}

/**
 * Moves a textarea's caret one page up or down — an elm-lang extension for code editors, matching
 * the JavaScript backend's `dom.js`. `direction` is "up" or anything else for down.
 */
export function pageCaret(id: string): (direction: string) => Task<Error, number> {
  return (direction) =>
    task<Error, number>(async () => {
      const el = window.document.getElementById(id);
      if (el === null || !(el instanceof HTMLTextAreaElement)) {
        return notFound<number>(id);
      }
      const before = el.value.slice(0, el.selectionStart);
      const currentLine = before.split("\n").length - 1;
      const linesPerPage = Math.max(Math.floor(el.clientHeight / 18), 1);
      const all = el.value.split("\n");
      const target = direction === "up" ? currentLine - linesPerPage : currentLine + linesPerPage;
      const clamped = Math.min(Math.max(target, 0), all.length - 1);
      let offset = 0;
      for (let i = 0; i < clamped; i++) {
        offset += all[i].length + 1;
      }
      el.selectionStart = offset;
      el.selectionEnd = offset;
      return c1("Ok", offset);
    });
}
