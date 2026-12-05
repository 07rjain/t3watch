import "@fontsource-variable/inter";
import "./styles.css";
import { mountWatchShowcase } from "./watchShowcase";

const nav = document.getElementById("top-nav");
if (nav) {
  const syncNav = () => nav.classList.toggle("is-scrolled", window.scrollY > 12);
  window.addEventListener("scroll", syncNav, { passive: true });
  syncNav();
}

const watchScreen = document.getElementById("watch-screen");
const caption = document.getElementById("showcase-caption");
const tabs = document.querySelectorAll<HTMLButtonElement>(".screen-tab");
if (watchScreen && caption && tabs.length > 0) {
  mountWatchShowcase(watchScreen, caption, tabs);
}

const copyTimers = new WeakMap<HTMLButtonElement, number>();

document.querySelectorAll<HTMLButtonElement>("[data-copy]").forEach((btn) => {
  btn.addEventListener("click", async () => {
    const value = btn.dataset.copy;
    if (!value) return;
    try {
      await navigator.clipboard.writeText(value);
      const prev = copyTimers.get(btn);
      if (prev) window.clearTimeout(prev);
      btn.textContent = "Copied";
      btn.classList.add("is-copied");
      const timer = window.setTimeout(() => {
        btn.textContent = "Copy";
        btn.classList.remove("is-copied");
      }, 1800);
      copyTimers.set(btn, timer);
    } catch {
      btn.textContent = "Select text";
    }
  });
});
