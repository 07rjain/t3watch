export type WatchScreen = "machines" | "threads" | "detail" | "usage";
export type ApprovalDecision = "pending" | "approved" | "declined";

interface MachineItem {
  id: string;
  label: string;
  summary: string;
  dotColor: string;
  warn: boolean;
}

const MACHINES: MachineItem[] = [
  {
    id: "macbook",
    label: "macbook-pro",
    summary: "1 needs attention",
    dotColor: "#ffb900",
    warn: true,
  },
  {
    id: "linux",
    label: "dev-linux-box",
    summary: "All clear",
    dotColor: "#34d399",
    warn: false,
  },
];

const CAPTIONS: Record<WatchScreen, string> = {
  machines:
    "Machines lists every paired T3 Code host with live attention counts. Tap a machine to inspect its threads.",
  threads:
    "Threads puts blocked approvals first, followed by active runs and recent work. Tap a thread or open Usage.",
  detail:
    "Read user bubbles, proposed plans, and approve or decline supported tool calls once right from your wrist.",
  usage:
    "Track today’s recorded token spend and live remaining-quota bars colored by provider.",
};

const ICON_BACK = `<svg width="13" height="13" viewBox="0 0 24 24" fill="currentColor" aria-hidden="true"><path d="M14.71,6.71a1,1 0,0 1,0 1.41L10.83,12l3.88,3.88a1,1 0,1 1,-1.41 1.41l-4.59,-4.59a1,1 0,0 1,0 -1.41L13.3,6.7a1,1 0,0 1,1.41 0.01Z"/></svg>`;
const ICON_CHEVRON = `<svg class="w-chevron" width="14" height="14" viewBox="0 0 24 24" fill="currentColor" aria-hidden="true"><path d="M9.29,6.71a1,1 0,0 0,0 1.41L13.17,12l-3.88,3.88a1,1 0,1 0,1.41 1.41l4.59,-4.59a1,1 0,0 0,0 -1.41L10.7,6.7a1,1 0,0 0,-1.41 0.01Z"/></svg>`;
const ICON_REFRESH = `<svg width="13" height="13" viewBox="0 0 24 24" fill="currentColor" aria-hidden="true"><path d="M17.65,6.35A7.96,7.96 0,0 0,12 4a8,8 0,1 0,7.75 10h-2.08A6,6 0,1 1,12 6c1.66,0 3.14,0.69 4.22,1.78L13,11h7V4l-2.35,2.35Z"/></svg>`;
const ICON_NEW_THREAD = `<svg width="13" height="13" viewBox="0 0 24 24" fill="currentColor" aria-hidden="true"><path d="M7,6 L6,6 C4.3431,6 3,7.3431 3,9 L3,18 C3,19.6569 4.3431,21 6,21 L15,21 C16.6569,21 18,19.6569 18,18 L18,17 C18,16.4477 17.5523,16 17,16 C16.4477,16 16,16.4477 16,17 L16,18 C16,18.5523 15.5523,19 15,19 L6,19 C5.4477,19 5,18.5523 5,18 L5,9 C5,8.4477 5.4477,8 6,8 L7,8 C7.5523,8 8,7.5523 8,7 C8,6.4477 7.5523,6 7,6 Z M21.0921,5.8779 L21.092,5.8778 L20.3849,6.5849 L21.092,7.292 C22.3027,6.0814 22.3027,4.1186 21.092,2.908 C19.8814,1.6973 17.9186,1.6973 16.708,2.908 L8.2942,11.2916 C8.1059,11.4793 8,11.7342 8,12 L8,15 C8,15.5523 8.4477,16 9,16 L12,16 C12.2658,16 12.5207,15.8942 12.7084,15.7058 L21.0934,7.2908 C21.4832,6.8996 21.4821,6.2665 21.0908,5.8766 C20.6996,5.4868 20.0665,5.4879 19.6766,5.8792 L11.2916,14.2942 L12,14 L9,14 L10,15 L10,12 L9.7058,12.7084 L18.1209,4.3235 C18.5518,3.8926 19.2482,3.8926 19.6778,4.3222 C20.1074,4.7518 20.1074,5.4482 19.6778,5.8778 C19.2873,6.2683 19.2873,6.9015 19.6778,7.292 L19.6779,7.2921 C20.0684,7.6826 20.7016,7.6826 21.0921,7.2921 C21.4826,6.9016 21.4826,6.2684 21.0921,5.8779 Z"/></svg>`;
const ICON_USAGE = `<svg width="13" height="13" viewBox="0 0 24 24" fill="currentColor" aria-hidden="true"><path fill-rule="evenodd" d="M4,20V10H8V20ZM10,20V4H14V20ZM16,20V7H20V20Z"/></svg>`;
const ICON_CHATS = `<svg width="13" height="13" viewBox="0 0 24 24" fill="currentColor" aria-hidden="true"><path d="M20,2H4C2.9,2 2,2.9 2,4V22L6,18H20C21.1,18 22,17.1 22,16V4C22,2.9 21.1,2 20,2ZM20,16H5.17L4,17.17V4H20V16ZM6,6H18V8H6V6ZM6,10H16V12H6V10Z"/></svg>`;
const ICON_MARK = `<svg class="w-brand-mark" viewBox="15.5309 37 94.3941 56.96" fill="currentColor" aria-hidden="true"><path d="M33.4509 93V47.56H15.5309V37H64.3309V47.56H46.4109V93H33.4509ZM86.7253 93.96C82.832 93.96 78.9653 93.4533 75.1253 92.44C71.2853 91.3733 68.032 89.88 65.3653 87.96L70.4053 78.04C72.5386 79.5867 75.0186 80.8133 77.8453 81.72C80.672 82.6267 83.5253 83.08 86.4053 83.08C89.6586 83.08 92.2186 82.44 94.0853 81.16C95.952 79.88 96.8853 78.12 96.8853 75.88C96.8853 73.7467 96.0586 72.0667 94.4053 70.84C92.752 69.6133 90.0853 69 86.4053 69H80.4853V60.44L96.0853 42.76L97.5253 47.4H68.1653V37H107.365V45.4L91.8453 63.08L85.2853 59.32H89.0453C95.9253 59.32 101.125 60.8667 104.645 63.96C108.165 67.0533 109.925 71.0267 109.925 75.88C109.925 79.0267 109.099 81.9867 107.445 84.76C105.792 87.48 103.259 89.6933 99.8453 91.4C96.432 93.1067 92.0586 93.96 86.7253 93.96Z"/></svg>`;

function dotHtml(color: string, halo = true): string {
  const shadow = halo ? `box-shadow: 0 0 0 3px ${color}33;` : "";
  return `<span class="w-dot-box"><span class="w-dot" style="background:${color};${shadow}"></span></span>`;
}

export function mountWatchShowcase(
  screenEl: HTMLElement,
  captionEl: HTMLElement,
  tabButtons: NodeListOf<HTMLButtonElement>,
): void {
  let activeScreen: WatchScreen = "machines";
  let selectedMachine = "macbook-pro";
  let approval: ApprovalDecision = "pending";
  let refreshedLabel = "Updated 10:42 AM";

  const renderMachines = (): string => `
    <div class="w-stack">
      <div class="w-brand">
        ${ICON_MARK}
        <span class="w-brand-badge">WATCH</span>
      </div>

      <div class="w-section"><span>Environments</span></div>
      <div class="w-group">
        ${MACHINES.map(
          (m, i) => `
          ${i > 0 ? '<div class="w-divider"></div>' : ""}
          <button class="w-row" type="button" data-open-machine="${m.label}">
            ${dotHtml(m.dotColor, true)}
            <span class="w-row-body">
              <span class="w-row-title">${m.label}</span>
              <span class="w-row-sub${m.warn ? " is-warn" : ""}">${m.summary}</span>
            </span>
            ${ICON_CHEVRON}
          </button>
        `,
        ).join("")}
      </div>

      <button class="w-pill w-pill-secondary" type="button" data-action="refresh">
        ${ICON_REFRESH}
        <span>Refresh</span>
      </button>
      <button class="w-pill w-pill-secondary" type="button" data-goto="threads">
        <span>Add machine</span>
      </button>
    </div>
  `;

  const renderThreads = (): string => `
    <div class="w-stack">
      <div class="w-back-wrap">
        <button class="w-back-pill" type="button" data-goto="machines">
          ${ICON_BACK}
          <span>Machines</span>
        </button>
      </div>

      <div class="w-heading-row">
        ${dotHtml("#34d399", true)}
        <div class="w-heading">${selectedMachine}</div>
      </div>
      <div class="w-note">${refreshedLabel}</div>

      <button class="w-pill w-pill-primary" type="button" data-goto="detail">
        ${ICON_NEW_THREAD}
        <span>New thread</span>
      </button>

      <div class="w-pill-row">
        <button class="w-pill w-pill-secondary" type="button" data-goto="usage">
          ${ICON_USAGE}
          <span>Usage</span>
        </button>
        <button class="w-pill w-pill-secondary" type="button" data-action="refresh">
          ${ICON_REFRESH}
          <span>Refresh</span>
        </button>
      </div>

      <div class="w-section"><span>Needs attention</span></div>
      <div class="w-group">
        <button class="w-row" type="button" data-goto="detail">
          <span class="w-row-body">
            <span class="w-status-line" style="color:#ffb900">
              <span class="w-dot-sm" style="background:#ffb900;box-shadow:0 0 0 3px #ffb90033"></span>
              <span>Approval</span>
            </span>
            <span class="w-row-title">Fix DPoP retry race on reconnect</span>
            <span class="w-row-sub">t3watch</span>
          </span>
          ${ICON_CHEVRON}
        </button>
      </div>

      <div class="w-section"><span>Working</span></div>
      <div class="w-group">
        <button class="w-row" type="button" data-goto="detail">
          <span class="w-row-body">
            <span class="w-status-line" style="color:#38bdf8">
              <span class="w-dot-sm" style="background:#38bdf8;box-shadow:0 0 0 3px #38bdf833"></span>
              <span>Running</span>
            </span>
            <span class="w-row-title">Port dark surface tokens to Wear OS</span>
            <span class="w-row-sub">t3code</span>
          </span>
          ${ICON_CHEVRON}
        </button>
      </div>

      <div class="w-section"><span>Recent</span></div>
      <div class="w-group">
        <button class="w-row" type="button" data-goto="detail">
          <span class="w-row-body">
            <span class="w-status-line" style="color:#6ee7b7">
              <span class="w-dot-sm" style="background:#6ee7b7"></span>
              <span>Done</span>
            </span>
            <span class="w-row-title">Add provider remaining-quota bars</span>
            <span class="w-row-sub">t3watch</span>
          </span>
          ${ICON_CHEVRON}
        </button>
      </div>
    </div>
  `;

  const renderApprovalCard = (): string => {
    if (approval === "approved") {
      return `
        <div class="w-card">
          <div class="w-eyebrow-ok">APPROVED ONCE</div>
          <div class="w-approval-text">Allowed test run on ${selectedMachine}. Turn resumed.</div>
          <button class="w-pill w-pill-secondary" type="button" data-approval="pending">Reset demo</button>
        </div>
      `;
    }
    if (approval === "declined") {
      return `
        <div class="w-card">
          <div class="w-eyebrow-danger">DECLINED</div>
          <div class="w-approval-text">Command blocked. Waiting for your next instruction.</div>
          <button class="w-pill w-pill-secondary" type="button" data-approval="pending">Reset demo</button>
        </div>
      `;
    }
    return `
      <div class="w-card">
        <div class="w-eyebrow-warn">APPROVAL NEEDED</div>
        <div class="w-approval-text">Run gradle testDebugUnitTest in apps/watch</div>
        <button class="w-pill w-pill-primary" type="button" data-approval="approved">Approve once</button>
        <button class="w-pill w-pill-danger" type="button" data-approval="declined">Decline</button>
      </div>
    `;
  };

  const renderDetail = (): string => `
    <div class="w-stack">
      <div class="w-back-wrap">
        <button class="w-back-pill" type="button" data-goto="threads">
          ${ICON_BACK}
          <span>Threads</span>
        </button>
      </div>

      <div class="w-heading">Fix DPoP retry race</div>

      <div class="w-pill-row">
        <button class="w-pill w-pill-secondary" type="button" data-action="refresh">
          ${ICON_REFRESH}
          <span>Refresh</span>
        </button>
        <button class="w-pill w-pill-primary" type="button" data-goto="usage">
          ${ICON_CHATS}
          <span>Actions</span>
        </button>
      </div>

      ${renderApprovalCard()}

      <div class="w-user-bubble">
        Reproduce the DPoP nonce mismatch on reconnect and verify unit tests pass.
      </div>

      <div class="w-card">
        <div class="w-plan-title">Proposed plan</div>
        <div class="w-body-copy">
          1. Cache fresh server nonce per origin.<br/>
          2. Retry 401 once with updated proof.<br/>
          3. Add unit test in DpopTest.kt.
        </div>
      </div>

      <div class="w-assistant">
        <div class="w-assistant-label">Assistant</div>
        <div class="w-body-copy">
          Updated WatchApi.kt to refresh the DPoP proof when the server rotates nonces. Ready to run unit tests.
        </div>
      </div>
    </div>
  `;

  const renderUsage = (): string => `
    <div class="w-stack">
      <div class="w-back-wrap">
        <button class="w-back-pill" type="button" data-goto="threads">
          ${ICON_BACK}
          <span>Threads</span>
        </button>
      </div>

      <div class="w-heading">Usage</div>

      <div class="w-section"><span>Today</span></div>
      <div class="w-group">
        <div class="w-spend">
          <div class="w-spend-amount">$14.82</div>
          <div class="w-spend-tokens">1,428,900 tokens</div>
        </div>
      </div>

      <div class="w-section"><span>Provider limits</span></div>
      <div class="w-group">
        <div class="w-usage-row">
          <div class="w-usage-top">
            <span class="w-usage-name">Claude &middot; 5h window</span>
            <span class="w-usage-pct">72% left</span>
          </div>
          <div class="w-usage-track">
            <div class="w-usage-fill" style="width:72%;background:#d97757"></div>
          </div>
          <div class="w-usage-reset">Resets Dec 5, 14:30</div>
        </div>

        <div class="w-divider"></div>

        <div class="w-usage-row">
          <div class="w-usage-top">
            <span class="w-usage-name">Codex &middot; 5h window</span>
            <span class="w-usage-pct">88% left</span>
          </div>
          <div class="w-usage-track">
            <div class="w-usage-fill" style="width:88%;background:#e6e6e6"></div>
          </div>
          <div class="w-usage-reset">Resets Dec 5, 15:00</div>
        </div>

        <div class="w-divider"></div>

        <div class="w-usage-row">
          <div class="w-usage-top">
            <span class="w-usage-name">Claude &middot; 7d window</span>
            <span class="w-usage-pct">24% left</span>
          </div>
          <div class="w-usage-track">
            <div class="w-usage-fill" style="width:24%;background:#f59e0b"></div>
          </div>
          <div class="w-usage-reset">Resets Dec 9, 09:00</div>
        </div>
      </div>

      <button class="w-pill w-pill-secondary" type="button" data-action="refresh">
        ${ICON_REFRESH}
        <span>Refresh</span>
      </button>
    </div>
  `;

  const render = (): void => {
    switch (activeScreen) {
      case "machines":
        screenEl.innerHTML = renderMachines();
        break;
      case "threads":
        screenEl.innerHTML = renderThreads();
        break;
      case "detail":
        screenEl.innerHTML = renderDetail();
        break;
      case "usage":
        screenEl.innerHTML = renderUsage();
        break;
    }
    screenEl.scrollTop = 0;
    captionEl.textContent = CAPTIONS[activeScreen];

    tabButtons.forEach((btn) => {
      const match = btn.dataset.screen === activeScreen;
      btn.classList.toggle("is-active", match);
      btn.setAttribute("aria-selected", match ? "true" : "false");
    });
  };

  tabButtons.forEach((btn) => {
    btn.addEventListener("click", () => {
      const next = btn.dataset.screen as WatchScreen | undefined;
      if (next) {
        activeScreen = next;
        render();
      }
    });
  });

  screenEl.addEventListener("click", (event) => {
    const target = (event.target as HTMLElement | null)?.closest<HTMLButtonElement>("button");
    if (!target) return;

    const machine = target.dataset.openMachine;
    if (machine) {
      selectedMachine = machine;
      activeScreen = "threads";
      render();
      return;
    }

    const goto = target.dataset.goto as WatchScreen | undefined;
    if (goto) {
      activeScreen = goto;
      render();
      return;
    }

    const decision = target.dataset.approval as ApprovalDecision | undefined;
    if (decision) {
      approval = decision;
      render();
      return;
    }

    if (target.dataset.action === "refresh") {
      const now = new Date();
      refreshedLabel = `Updated ${now.toLocaleTimeString([], { hour: "numeric", minute: "2-digit" })}`;
      render();
    }
  });

  render();
}
