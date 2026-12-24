// Shared light/dark theme for every page of the site. Applies the saved theme (or the OS
// preference when none is saved) by setting `data-theme` on <html>, and mounts a fixed toggle
// button in the top-right corner that flips and persists the choice.
(function () {
  var KEY = "theme";
  var root = document.documentElement;

  function osDark() {
    return window.matchMedia && window.matchMedia("(prefers-color-scheme: dark)").matches;
  }
  function saved() {
    try { return localStorage.getItem(KEY); } catch (e) { return null; }
  }
  function current() {
    return root.getAttribute("data-theme") || (saved() || (osDark() ? "dark" : "light"));
  }
  // Apply as early as this script runs so the page paints in the right theme.
  root.setAttribute("data-theme", current());

  function updateButton(theme) {
    if (!btn) return;
    var dark = theme === "dark";
    btn.textContent = dark ? "\u2600\uFE0F" : "\uD83C\uDF19";
    btn.title = dark ? "Switch to light theme" : "Switch to dark theme";
    btn.setAttribute("aria-pressed", dark ? "true" : "false");
  }

  function apply(theme) {
    root.setAttribute("data-theme", theme);
    try { localStorage.setItem(KEY, theme); } catch (e) {}
    updateButton(theme);
  }

  var btn = document.createElement("button");
  btn.id = "theme-toggle";
  btn.type = "button";
  btn.setAttribute("aria-label", "Toggle dark mode");
  // Fallback inline positioning for standalone pages (e.g. editor.html) that do not load nav.css.
  if (!document.querySelector('link[href="nav.css"]')) {
    btn.setAttribute(
      "style",
      "position:fixed;top:12px;right:14px;z-index:99999;border:none;border-radius:999px;" +
        "width:36px;height:36px;font-size:16px;line-height:1;cursor:pointer;" +
        "background:rgba(127,127,127,0.18);color:inherit;"
    );
  }
  btn.addEventListener("click", function () {
    apply(current() === "dark" ? "light" : "dark");
  });

  function mount() {
    if (document.body && !document.getElementById("theme-toggle")) {
      document.body.appendChild(btn);
      updateButton(current());
    }
  }
  if (document.readyState === "loading") {
    document.addEventListener("DOMContentLoaded", mount);
  } else {
    mount();
  }
})();
