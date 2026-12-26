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
    gesture = { origin: event, id: event.pointerId, x: event.clientX, y: event.clientY,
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
      // Capture only after committing to a drag, leaving taps and selection alone.
      if (element.hasPointerCapture?.(event.pointerId) === false &&
          event.buttons !== 0) element.setPointerCapture(event.pointerId);
    }
    event.preventDefault();
    const distance = gesture.lastY - event.clientY;
    // A finger sliding along the edge can produce repeated identical Y samples.
    // Keep the time of the last real movement so a deliberate pause still stops.
    if (distance === 0) return;
    const elapsed = event.timeStamp - gesture.lastTime;
    if (elapsed > 0) {
      // Smooth short samples without carrying speed across a pause or reversal.
      const sample = distance / elapsed;
      const weight = gesture.velocity * sample > 0 ? Math.min(1, elapsed / 40) : 1;
      gesture.velocity += weight * (sample - gesture.velocity);
    }
    // CSS pixels per millisecond. Track slow drags directly and keep the old low-speed curve, then reach 6x at 1.2 px/ms.
    const speed = Math.abs(gesture.velocity);
    const ramp = Math.min(1, Math.max(0, speed - 0.2));
    const gain = 1 + 2 * ramp + 6 * Math.max(0, ramp - 0.5);
    gesture.releaseSpeed = gesture.velocity * gain;
    drag(gesture, distance * gain);
    gesture.lastTime = event.timeStamp;
    gesture.lastY = event.clientY;
  };
  function drag(state, pixels) {
    state.remainder += pixels;
    const height = Math.max(1, lineHeight());
    const lines = Math.trunc(state.remainder / height);
    if (lines) {
      state.remainder -= lines * height;
      scroll(lines, state.origin);
    }
  }
  const up = (event) => {
    if (gesture?.id !== event.pointerId) return;
    const state = gesture;
    stop();
    if (!state.scrolling || event.timeStamp - state.lastTime > 70 || Math.abs(state.velocity) < 0.35) return;
    if (event.type === "pointercancel") {
      // Android may cancel a fling at the WebView boundary. Respect other cancels.
      const bounds = element.getBoundingClientRect();
      const atEdge = state.velocity < 0 ? state.lastY >= bounds.bottom - 8 : state.lastY <= bounds.top + 8;
      if (!atEdge) return;
    }
    let velocity = Math.max(-10, Math.min(10, state.releaseSpeed));
    let last = event.timeStamp;
    const coast = (now) => {
      frame = null;
      // A delayed frame should neither end a fling nor dump a backlog of wheels.
      const dt = Math.min(50, Math.max(0, now - last));
      last = now;
      // Integrate exponential decay so refresh rate does not change the distance.
      const decay = Math.exp(-dt / 250);
      drag(state, velocity * 250 * (1 - decay));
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
