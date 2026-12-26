export function installTouchScroll(element, { lineHeight, scroll, select }) {
  let gesture = null;
  let timer = null;
  const stop = () => {
    clearTimeout(timer);
    timer = null;
    gesture = null;
  };
  const down = (event) => {
    if (event.pointerType !== "touch") return;
    if (gesture) {
      stop();
      return;
    }
    gesture = { id: event.pointerId, x: event.clientX, y: event.clientY,
      lastY: event.clientY, lastTime: event.timeStamp, velocity: 0,
      remainder: 0, scrolling: false, selecting: false };
    timer = setTimeout(() => {
      if (!gesture) return;
      gesture.selecting = true;
      select(event);
    }, 500);
  };
  const move = (event) => {
    if (!gesture || event.pointerId !== gesture.id || gesture.selecting) return;
    if (!gesture.scrolling) {
      if (Math.hypot(event.clientX - gesture.x, event.clientY - gesture.y) <= 8) return;
      clearTimeout(timer);
      if (Math.abs(event.clientY - gesture.y) <= Math.abs(event.clientX - gesture.x)) {
        stop();
        return;
      }
      gesture.scrolling = true;
    }
    event.preventDefault();
    const distance = gesture.lastY - event.clientY;
    const elapsed = event.timeStamp - gesture.lastTime;
    if (elapsed > 0) {
      // Smooth short samples without carrying speed across a pause or reversal.
      const sample = distance / elapsed;
      const weight = gesture.velocity * sample > 0 ? Math.min(1, elapsed / 40) : 1;
      gesture.velocity += weight * (sample - gesture.velocity);
    }
    // CSS pixels per millisecond. Track slow drags directly and cap fast swipes at 3x.
    const speed = Math.abs(gesture.velocity);
    const gain = 1 + 2 * Math.min(1, Math.max(0, speed - 0.2));
    gesture.remainder += distance * gain;
    gesture.lastTime = event.timeStamp;
    gesture.lastY = event.clientY;
    const height = Math.max(1, lineHeight());
    const lines = Math.trunc(gesture.remainder / height);
    if (lines) {
      gesture.remainder -= lines * height;
      scroll(lines, event);
    }
  };
  const up = (event) => {
    if (gesture?.id === event.pointerId) stop();
  };
  element.addEventListener("pointerdown", down);
  element.addEventListener("pointermove", move, { passive: false });
  element.addEventListener("pointerup", up);
  element.addEventListener("pointercancel", up);
  return () => {
    stop();
    element.removeEventListener("pointerdown", down);
    element.removeEventListener("pointermove", move);
    element.removeEventListener("pointerup", up);
    element.removeEventListener("pointercancel", up);
  };
}

// Turns dragged rows into whole wheel steps and keeps the remainder.
// Negative rows and steps point into history (wheel up).
export function wheelAccumulator(rowsPerWheel = 3) {
  let rows = 0;
  return {
    add(lines) {
      rows += lines;
      const steps = Math.trunc(rows / rowsPerWheel);
      rows -= steps * rowsPerWheel;
      return steps || 0;
    },
    reset() {
      rows = 0;
    },
  };
}
