(() => {
  const REPO = "officialedgarworks-oss/Hisab";
  const RELEASES_URL = `https://github.com/${REPO}/releases`;
  const API_LATEST = `https://api.github.com/repos/${REPO}/releases/latest`;
  const API_LIST = `https://api.github.com/repos/${REPO}/releases?per_page=1`;

  const MODE_DATA = {
    personal: {
      badge: { en: "Personal", bn: "ব্যক্তিগত" },
      label: { en: "Net Balance · Monthly", bn: "মোট ব্যালেন্স · মাসিক" },
      balance: { en: "৳ 24,850", bn: "৳ ২৪,৮৫০" },
      inLabel: { en: "Income", bn: "আয়" },
      inVal: { en: "+৳ 42,000", bn: "+৳ ৪২,০০০" },
      outLabel: { en: "Spent", bn: "খরচ" },
      outVal: { en: "−৳ 17,150", bn: "−৳ ১৭,১৫০" },
      items: [
        { en: "Weekly groceries", bn: "সাপ্তাহিক বাজার", subEn: "Cash · Today", subBn: "নগদ · আজ", amtEn: "−৳ 1,450", amtBn: "−৳ ১,৪৫০", neg: true },
        { en: "Monthly salary", bn: "মাসিক বেতন", subEn: "Bank · 1st", subBn: "ব্যাংক · ১ তারিখ", amtEn: "+৳ 42,000", amtBn: "+৳ ৪২,০০০", neg: false },
        { en: "Emergency fund", bn: "জরুরি সঞ্চয়", subEn: "Goal · 68%", subBn: "লক্ষ্য · ৬৮%", amtEn: "−৳ 4,000", amtBn: "−৳ ৪,০০০", neg: true },
      ],
    },
    student: {
      badge: { en: "Student", bn: "শিক্ষার্থী" },
      label: { en: "Remaining Allowance", bn: "অবশিষ্ট পকেটমানি" },
      balance: { en: "৳ 3,420", bn: "৳ ৩,৪২০" },
      inLabel: { en: "Budget", bn: "বাজেট" },
      inVal: { en: "+৳ 8,500", bn: "+৳ ৮,৫০০" },
      outLabel: { en: "Spent", bn: "খরচ" },
      outVal: { en: "−৳ 5,080", bn: "−৳ ৫,০৮০" },
      items: [
        { en: "Mess meal split", bn: "মেস মিল ভাগাভাগি", subEn: "Split · 4 friends", subBn: "স্প্লিট · ৪ জন", amtEn: "−৳ 620", amtBn: "−৳ ৬২০", neg: true },
        { en: "Campus transport", bn: "যাতায়াত ভাড়া", subEn: "bKash · Today", subBn: "বিকাশ · আজ", amtEn: "−৳ 90", amtBn: "−৳ ৯০", neg: true },
        { en: "Tutoring stipend", bn: "টিউশন সম্মানী", subEn: "Cash · Yesterday", subBn: "নগদ · গতকাল", amtEn: "+৳ 3,500", amtBn: "+৳ ৩,৫০০", neg: false },
      ],
    },
    professional: {
      badge: { en: "Professional", bn: "পেশাদার" },
      label: { en: "Cash Flow · This Month", bn: "ক্যাশ-ফ্লো · এই মাস" },
      balance: { en: "৳ 68,200", bn: "৳ ৬৮,২০০" },
      inLabel: { en: "Inflow", bn: "মোট আয়" },
      inVal: { en: "+৳ 112,000", bn: "+৳ ১,১২,০০০" },
      outLabel: { en: "Outflow", bn: "মোট খরচ" },
      outVal: { en: "−৳ 43,800", bn: "−৳ ৪৩,৮০০" },
      items: [
        { en: "Apartment rent", bn: "বাসা ভাড়া", subEn: "Bank · Recurring", subBn: "ব্যাংক · রিকারিং", amtEn: "−৳ 22,000", amtBn: "−৳ ২২,০০০", neg: true },
        { en: "Consulting invoice", bn: "কনসালটিং ফি", subEn: "Bank · Cleared", subBn: "ব্যাংক · প্রাপ্ত", amtEn: "+৳ 32,000", amtBn: "+৳ ৩২,০০০", neg: false },
        { en: "Utilities & fiber", bn: "বিদ্যুৎ ও ইন্টারনেট", subEn: "Card · Auto", subBn: "কার্ড · অটো", amtEn: "−৳ 3,650", amtBn: "−৳ ৩,৬৫০", neg: true },
      ],
    },
  };

  let currentMode = "personal";
  let currentLang = "en";
  try {
    currentLang = localStorage.getItem("hisab_lang") === "bn" ? "bn" : "en";
  } catch (_) {}

  function setLang(lang) {
    currentLang = lang === "bn" ? "bn" : "en";
    document.body.classList.toggle("bn", currentLang === "bn");
    document.documentElement.lang = currentLang;
    const toggle = document.getElementById("langToggle");
    if (toggle) toggle.textContent = currentLang === "bn" ? "English" : "বাংলা";
    try {
      localStorage.setItem("hisab_lang", currentLang);
    } catch (_) {}
    renderMode(currentMode);
  }

  function renderMode(mode) {
    currentMode = MODE_DATA[mode] ? mode : "personal";
    const d = MODE_DATA[currentMode];
    const lang = currentLang;
    const set = (id, text) => {
      const el = document.getElementById(id);
      if (el) el.textContent = text;
    };
    set("previewModeBadge", d.badge[lang]);
    set("previewCardLabel", d.label[lang]);
    set("previewBalance", d.balance[lang]);
    set("previewInLabel", d.inLabel[lang]);
    set("previewIn", d.inVal[lang]);
    set("previewOutLabel", d.outLabel[lang]);
    set("previewOut", d.outVal[lang]);

    const list = document.getElementById("previewItems");
    if (list) {
      list.innerHTML = "";
      d.items.forEach((item) => {
        const row = document.createElement("div");
        row.className = "preview-row";
        const left = document.createElement("div");
        const title = document.createElement("strong");
        title.textContent = item[lang];
        const sub = document.createElement("small");
        sub.textContent = lang === "bn" ? item.subBn : item.subEn;
        left.appendChild(title);
        left.appendChild(sub);

        const amt = document.createElement("span");
        amt.className = `amt ${item.neg ? "neg" : "pos"}`;
        amt.textContent = lang === "bn" ? item.amtBn : item.amtEn;

        row.appendChild(left);
        row.appendChild(amt);
        list.appendChild(row);
      });
    }

    document.querySelectorAll(".tab-btn").forEach((btn) => {
      const active = btn.dataset.mode === currentMode;
      btn.classList.toggle("active", active);
      btn.setAttribute("aria-selected", String(active));
    });
  }

  function formatMiB(bytes) {
    if (!bytes || Number.isNaN(bytes)) return "";
    return `${(bytes / (1024 * 1024)).toFixed(1)} MB`;
  }

  function applyRelease(release) {
    const assets = Array.isArray(release.assets) ? release.assets : [];
    const apk = assets.find((a) => typeof a.name === "string" && a.name.toLowerCase().endsWith(".apk"));
    const sums = assets.find((a) => typeof a.name === "string" && a.name.toLowerCase().includes("sha256"));
    const tag = release.tag_name || release.name || "Latest";

    const badge = document.getElementById("releaseVersionBadge");
    const heroBtn = document.getElementById("heroDownloadBtn");
    const mainBtn = document.getElementById("mainDownloadBtn");
    const heroEn = document.getElementById("heroDownloadLabel");
    const heroBn = document.getElementById("heroDownloadLabelBn");
    const mainEn = document.getElementById("mainDownloadLabel");
    const mainBn = document.getElementById("mainDownloadLabelBn");
    const sizeSlot = document.getElementById("apkSizeSlot");
    const checksumLink = document.getElementById("checksumLink");
    const checksumEn = document.getElementById("checksumLabel");
    const checksumBn = document.getElementById("checksumLabelBn");

    if (apk && apk.browser_download_url) {
      const size = formatMiB(apk.size);
      if (heroBtn) heroBtn.href = apk.browser_download_url;
      if (mainBtn) mainBtn.href = apk.browser_download_url;
      if (heroEn) heroEn.textContent = `Download APK (${tag})`;
      if (heroBn) heroBn.textContent = `APK ডাউনলোড (${tag})`;
      if (mainEn) mainEn.textContent = `Download ${apk.name}`;
      if (mainBn) mainBn.textContent = `${apk.name} ডাউনলোড`;
      if (badge) {
        badge.classList.add("ready");
        badge.textContent = size ? `Latest: ${tag} · ${size}` : `Latest: ${tag}`;
      }
      if (sizeSlot && size) {
        sizeSlot.innerHTML = "";
        const s = document.createTextNode("Size: ");
        const c = document.createElement("code");
        c.textContent = size;
        sizeSlot.appendChild(s);
        sizeSlot.appendChild(c);
      }
      if (sums && sums.browser_download_url && checksumLink) {
        checksumLink.href = sums.browser_download_url;
        if (checksumEn) checksumEn.textContent = "SHA-256 Checksum";
        if (checksumBn) checksumBn.textContent = "SHA-256 চেকসাম";
      } else if (checksumLink) {
        checksumLink.href = release.html_url || RELEASES_URL;
        if (checksumEn) checksumEn.textContent = "Release Notes";
        if (checksumBn) checksumBn.textContent = "রিলিজ নোটস";
      }
    } else {
      applyNoRelease();
    }
  }

  function applyNoRelease() {
    const badge = document.getElementById("releaseVersionBadge");
    if (badge) {
      badge.innerHTML =
        '<span data-en>Run the Build APK workflow to publish your first release</span>' +
        '<span data-bn>প্রথম APK প্রকাশ করতে Build APK ওয়ার্কফ্লো চালান</span>';
    }
  }

  async function loadLatestRelease() {
    try {
      let res = await fetch(API_LATEST, { headers: { Accept: "application/vnd.github+json" } });
      if (res.ok) {
        applyRelease(await res.json());
        return;
      }
      // Fallback to list endpoint so pre-releases are discovered automatically.
      res = await fetch(API_LIST, { headers: { Accept: "application/vnd.github+json" } });
      if (res.ok) {
        const list = await res.json();
        if (Array.isArray(list) && list.length > 0) {
          applyRelease(list[0]);
          return;
        }
      }
      applyNoRelease();
    } catch (_) {
      applyNoRelease();
    }
  }

  document.addEventListener("DOMContentLoaded", () => {
    const yearEl = document.getElementById("year");
    if (yearEl) yearEl.textContent = String(new Date().getFullYear());

    const toggle = document.getElementById("langToggle");
    if (toggle) {
      toggle.addEventListener("click", () => setLang(currentLang === "bn" ? "en" : "bn"));
    }

    document.querySelectorAll(".tab-btn").forEach((btn) => {
      btn.addEventListener("click", () => renderMode(btn.dataset.mode));
    });

    setLang(currentLang);
    loadLatestRelease();
  });
})();
