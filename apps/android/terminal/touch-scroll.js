export function installTouchScroll(element, { lineHeight, scroll, select }) {
  let gesture = null;
  let timer = null;
  let frame = null;
  const stop = () => {
    if (frame !== null) cancelAnimationFrame(frame);
    frame = null;
    clearTimeout(timer);
    timer = null;
    gesture = null;
  };
  const down = (event) => {
    if (frame !== null) {
      stop();
      event.preventDefault();
    }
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
    gesture.releaseSpeed = gesture.velocity * gain;
    drag(gesture, distance * gain, event);
    gesture.lastTime = event.timeStamp;
    gesture.lastY = event.clientY;
  };
  function drag(state, pixels, event) {
    state.remainder += pixels;
    const height = Math.max(1, lineHeight());
    const lines = Math.trunc(state.remainder / height);
    if (lines) {
      state.remainder -= lines * height;
      scroll(lines, event);
    }
  }
  const up = (event) => {
    if (gesture?.id !== event.pointerId) return;
    const state = gesture;
    stop();
    if (event.type !== "pointerup" || !state.scrolling ||
        event.timeStamp - state.lastTime > 70 || Math.abs(state.velocity) < 0.35) return;
    let velocity = Math.max(-5, Math.min(5, state.releaseSpeed));
    let last = event.timeStamp;
    const coast = (now) => {
      frame = null;
      const dt = Math.max(0, now - last);
      if (dt > 100) return;
      last = now;
      // Integrate exponential decay so refresh rate does not change the distance.
      const decay = Math.exp(-dt / 250);
      drag(state, velocity * 250 * (1 - decay), event);
      velocity *= decay;
      if (Math.abs(velocity) > 0.05) frame = requestAnimationFrame(coast);
    };
    frame = requestAnimationFrame(coast);
  };
  element.addEventListener("pointerdown", down);
  element.addEventListener("pointermove", move, { passive: false });
  element.addEventListener("pointerup", up);
  element.addEventListener("pointercancel", up);
  const dispose = () => {
    stop();
    element.removeEventListener("pointerdown", down);
    element.removeEventListener("pointermove", move);
    element.removeEventListener("pointerup", up);
    element.removeEventListener("pointercancel", up);
  };
  dispose.stop = stop;
  return dispose;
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
