import "@fontsource-variable/inter";
import "./analytics";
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

// Keep download link, version, size, and SHA-256 synchronized with latest GitHub Release.
interface GitHubAsset {
  name: string;
  size: number;
  digest?: string;
  browser_download_url: string;
}
interface GitHubRelease {
  tag_name: string;
  html_url: string;
  assets: GitHubAsset[];
}

async function syncLatestRelease(): Promise<void> {
  try {
    const res = await fetch("https://api.github.com/repos/07rjain/t3watch/releases/latest", {
      headers: { Accept: "application/vnd.github+json" },
    });
    if (!res.ok) return;
    const release = (await res.json()) as GitHubRelease;
    const apk = release.assets.find((a) => a.name.endsWith(".apk"));
    if (!apk) return;

    const tag = release.tag_name;
    const kb = `${Math.round(apk.size / 1024)} KB`;
    const sha = apk.digest?.startsWith("sha256:") ? apk.digest.slice(7) : null;

    document.querySelectorAll<HTMLElement>("[data-release-tag]").forEach((el) => {
      el.textContent = tag;
    });
    document.querySelectorAll<HTMLAnchorElement>("[data-release-apk]").forEach((a) => {
      a.href = apk.browser_download_url;
    });
    document.querySelectorAll<HTMLAnchorElement>("[data-release-url]").forEach((a) => {
      a.href = release.html_url;
    });
    const apkNameEl = document.getElementById("apk-name");
    if (apkNameEl) apkNameEl.textContent = apk.name;
    const apkSizeEl = document.getElementById("apk-size");
    if (apkSizeEl) apkSizeEl.textContent = kb;
    if (sha) {
      const shaEl = document.getElementById("sha-value");
      if (shaEl) shaEl.textContent = sha;
      const shaCopy = document.getElementById("sha-copy") as HTMLButtonElement | null;
      if (shaCopy) shaCopy.dataset.copy = sha;
    }
  } catch {
    // Keep baked-in static release metadata if offline or rate-limited.
  }
}

void syncLatestRelease();
