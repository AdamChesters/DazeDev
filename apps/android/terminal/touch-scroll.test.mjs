import { test } from "node:test";
import assert from "node:assert/strict";
import { readFile } from "node:fs/promises";

const source = await readFile(new URL("./touch-scroll.js", import.meta.url), "utf8");
const { installTouchScroll, wheelAccumulator } = await import(`data:text/javascript;base64,${Buffer.from(source).toString("base64")}`);
function setup() {
  const element = new EventTarget();
  const lines = [];
  const targets = [];
  const captures = [];
  element.hasPointerCapture = () => false;
  element.setPointerCapture = (id) => captures.push(id);
  element.getBoundingClientRect = () => ({ top: 0, bottom: 400 });
  let selections = 0;
  const dispose = installTouchScroll(element, {
    lineHeight: () => 20, scroll: (n, origin) => { lines.push(n); targets.push([origin.clientX, origin.clientY]); }, select: () => selections++,
  });
  let time = 0;
  const send = (type, x, y, pointerType = "touch", pointerId = 1, elapsed = 500) => {
    const event = new Event(type, { cancelable: true });
    time += elapsed;
    Object.defineProperty(event, "timeStamp", { value: time });
    Object.assign(event, { clientX: x, clientY: y, pointerType, pointerId });
    element.dispatchEvent(event);
    return event;
  };
  return { lines, targets, captures, send, dispose, selections: () => selections };
}
test("drag down scrolls into history; reverse drag returns toward live output", () => {
  const f = setup();
  f.send("pointerdown", 50, 100);
  assert.equal(f.send("pointermove", 50, 200).defaultPrevented, true);
  f.send("pointermove", 50, 140);
  f.send("pointerup", 50, 140);
  assert.deepEqual(f.lines, [-5, 3]);
  f.dispose();
});
test("small moves accumulate into whole lines", () => {
  const f = setup();
  f.send("pointerdown", 50, 100);
  for (const y of [109, 115, 122, 133, 140]) f.send("pointermove", 50, y);
  assert.deepEqual(f.lines, [-1, -1]);
  f.dispose();
});
test("mouse, horizontal drag and cancelled gestures do not scroll", () => {
  const f = setup();
  f.send("pointerdown", 50, 100, "mouse");
  f.send("pointermove", 50, 200, "mouse");
  f.send("pointerdown", 50, 100);
  f.send("pointermove", 100, 105);
  f.send("pointerdown", 50, 100);
  f.send("pointercancel", 50, 100);
  f.send("pointermove", 50, 200);
  assert.deepEqual(f.lines, []);
  f.dispose();
});
test("long press still selects text and does not scroll", async () => {
  const f = setup();
  f.send("pointerdown", 50, 100);
  await new Promise((resolve) => setTimeout(resolve, 520));
  f.send("pointermove", 50, 200);
  assert.equal(f.selections(), 1);
  assert.deepEqual(f.lines, []);
  f.dispose();
});
test("wheel steps send one event per three scaled rows and keep the remainder", () => {
  const wheel = wheelAccumulator(3);
  assert.deepEqual([-1, -1, -1, -1, -1].map((n) => wheel.add(n)), [0, 0, -1, 0, 0]);
  assert.equal(wheel.add(-7), -3);
  assert.equal(wheel.add(4), 1);
  wheel.reset();
  assert.equal(wheel.add(2), 0);
  assert.equal(wheel.add(1), 1);
});
test("scroll callback keeps the initial touch coordinates", () => {
  const element = new EventTarget();
  const seen = [];
  installTouchScroll(element, { lineHeight: () => 10, scroll: (n, e) => seen.push([n, e.clientX, e.clientY]), select: () => {} });
  const send = (type, x, y) => {
    const event = new Event(type, { cancelable: true });
    Object.defineProperty(event, "timeStamp", { value: type === "pointerdown" ? 0 : 400 });
    Object.assign(event, { clientX: x, clientY: y, pointerType: "touch", pointerId: 1 });
    element.dispatchEvent(event);
  };
  send("pointerdown", 20, 100);
  send("pointermove", 20, 140);
  assert.deepEqual(seen, [[-4, 20, 100]]);
});

test("slow, medium and fast swipes scale from 1x to 6x in either direction", () => {
  for (const [dy, steps] of [[2, 1], [7, 7], [12, 36], [16, 48]]) {
    const f = setup();
    const wheel = wheelAccumulator();
    f.send("pointerdown", 50, 100);
    for (let i = 1; i <= 30; i++) f.send("pointermove", 50, 100 + i * dy, "touch", 1, 10);
    const up = f.lines.splice(0).map(wheel.add);
    assert.equal(up.reduce((a, b) => a + b, 0), -steps);
    for (let i = 29; i >= 0; i--) f.send("pointermove", 50, 100 + i * dy, "touch", 1, 10);
    assert.equal(f.lines.map(wheel.add).reduce((a, b) => a + b, 0), steps);
    f.dispose();
  }
});

test("slow corrections after a quick swipe stay precise", () => {
  const f = setup();
  f.send("pointerdown", 50, 100);
  f.send("pointermove", 50, 220, "touch", 1, 60);
  f.send("pointermove", 50, 240, "touch", 1, 200);
  f.send("pointermove", 50, 220, "touch", 1, 200);
  assert.deepEqual(f.lines, [-36, -1, 1]);
  f.dispose();
});

test("flings decelerate, stop on contact or input, and ignore slow releases", () => {
  let next = null;
  globalThis.requestAnimationFrame = (callback) => { next = callback; return 1; };
  globalThis.cancelAnimationFrame = () => { next = null; };
  try {
    const swipe = (duration = 60, type = "pointerup", pause = 5) => {
      const f = setup();
      f.send("pointerdown", 50, 100, "touch", 1, 0);
      f.send("pointermove", 50, 220, "touch", 1, duration);
      f.send(type, 50, 220, "touch", 1, pause);
      return f;
    };
    for (const args of [[600], [60, "pointercancel"], [60, "pointerup", 100]]) {
      const f = swipe(...args);
      assert.equal(next, null);
      f.dispose();
    }
    const f = swipe();
    for (let t = 85; next && t < 2000; t += 20) {
      const callback = next;
      next = null;
      callback(t);
    }
    assert.equal(next, null);
    assert.ok(f.lines.length > 5);
    assert.ok(f.lines[1] < f.lines.at(-1));
    assert.ok(f.lines.every(n => n < 0));
    f.dispose();
    const touch = swipe();
    assert.ok(touch.send("pointerdown", 50, 50).defaultPrevented);
    assert.equal(next, null);
    touch.dispose();
    const input = swipe();
    input.dispose.stop();
    assert.equal(next, null);
    input.dispose();
  } finally {
    delete globalThis.requestAnimationFrame;
    delete globalThis.cancelAnimationFrame;
  }
});

test("output, prompt and edge releases keep the same target and momentum", () => {
  let next;
  globalThis.requestAnimationFrame = (callback) => { next = callback; return 1; };
  globalThis.cancelAnimationFrame = () => { next = null; };
  try {
    const swipe = (start, type = "pointerup", pause = 5) => {
      const f = setup();
      f.send("pointerdown", 40, start, "touch", 1, 0);
      f.send("pointermove", 45, start + 120, "touch", 1, 60);
      f.send("pointermove", 50, start + 120, "touch", 1, 5);
      f.send(type, 50, start + 120, "touch", 1, pause);
      assert.deepEqual(f.captures, [1]);
      // The first frame is late enough to trigger the old abrupt cutoff.
      for (let t = 200; next && t < 3000; t += 16) {
        const callback = next;
        next = null;
        callback(t);
      }
      assert.equal(next, null);
      assert.ok(f.targets.every(([x, y]) => x === 40 && y === start));
      f.dispose();
      return f.lines;
    };
    const inside = swipe(100);
    assert.ok(inside.length > 5);
    assert.equal(inside.reduce((sum, n) => sum + n, 0), -160);
    assert.deepEqual(swipe(250), inside);
    assert.deepEqual(swipe(300), inside);
    assert.deepEqual(swipe(280, "pointercancel"), inside);
    assert.deepEqual(swipe(280, "pointerup", 90), [-36]);
  } finally {
    delete globalThis.requestAnimationFrame;
    delete globalThis.cancelAnimationFrame;
  }
});
