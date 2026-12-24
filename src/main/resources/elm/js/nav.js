// Shared sidebar & documentation UX enhancements:
// 1. Marks the current page link as active (and keeps it scrolled into view on desktop).
// 2. Folds <details class="group"> sections by default on mobile phones (<= 760px), keeping them
//    open on desktop and adapting cleanly on viewport resize.
// 3. Adds Copy buttons to code blocks across docs and example source pages.
// 4. Builds a collapsible "On this page" table of contents, heading anchor links, and Prev/Next
//    guide navigation on documentation pages.
(function () {
  var mobileQuery = window.matchMedia && window.matchMedia("(max-width: 760px)");
  var isMobile = mobileQuery ? mobileQuery.matches : window.innerWidth <= 760;

  // 1. Fold sidebar sections by default on mobile phones; expand on desktop.
  var groups = document.querySelectorAll(".sidebar details.group");
  function syncGroups(mobile) {
    for (var i = 0; i < groups.length; i++) {
      if (mobile) {
        groups[i].removeAttribute("open");
      } else {
        groups[i].setAttribute("open", "");
      }
    }
  }
  if (isMobile) {
    syncGroups(true);
  }
  if (mobileQuery && mobileQuery.addEventListener) {
    mobileQuery.addEventListener("change", function (e) {
      syncGroups(e.matches);
    });
  }

  // 2. Mark the active sidebar link from the current URL (skip the .brand wordmark).
  var here = location.pathname.split("/").pop() || "index.html";
  var links = document.querySelectorAll(".sidebar a[href]:not(.brand)");
  var activeLink = null;
  for (var i = 0; i < links.length; i++) {
    if (links[i].getAttribute("href") === here) {
      links[i].classList.add("active");
      links[i].setAttribute("aria-current", "page");
      activeLink = links[i];
    }
  }
  if (activeLink && !isMobile && activeLink.scrollIntoView) {
    activeLink.scrollIntoView({ block: "nearest" });
  }

  // 3. Add copy-to-clipboard buttons to fenced code blocks inside <main>.
  var pres = document.querySelectorAll("main pre");
  for (var p = 0; p < pres.length; p++) {
    (function (pre) {
      var code = pre.querySelector("code");
      if (!code) return;
      var wrap = document.createElement("div");
      wrap.className = "code-wrap";
      pre.parentNode.insertBefore(wrap, pre);
      wrap.appendChild(pre);

      var btn = document.createElement("button");
      btn.type = "button";
      btn.className = "copy-btn";
      btn.textContent = "Copy";
      btn.setAttribute("aria-label", "Copy code to clipboard");
      btn.addEventListener("click", function () {
        var text = code.textContent || "";
        function done() {
          btn.textContent = "Copied!";
          btn.classList.add("copied");
          setTimeout(function () {
            btn.textContent = "Copy";
            btn.classList.remove("copied");
          }, 1500);
        }
        if (navigator.clipboard && navigator.clipboard.writeText) {
          navigator.clipboard.writeText(text).then(done, function () {});
        } else {
          var ta = document.createElement("textarea");
          ta.value = text;
          ta.style.position = "fixed";
          ta.style.opacity = "0";
          document.body.appendChild(ta);
          ta.select();
          try { document.execCommand("copy"); done(); } catch (e) {}
          document.body.removeChild(ta);
        }
      });
      wrap.appendChild(btn);
    })(pres[p]);
  }

  // 4. Documentation-page enhancements (only on pages loading docs.css).
  var isDocPage = !!document.querySelector('link[href="docs.css"]');
  if (isDocPage) {
    var main = document.querySelector(".layout > main");
    if (main) {
      // Heading anchor links (#) on h2/h3 with ids.
      var headings = main.querySelectorAll("h2[id], h3[id]");
      for (var h = 0; h < headings.length; h++) {
        var id = headings[h].getAttribute("id");
        if (!id) continue;
        var anchor = document.createElement("a");
        anchor.className = "heading-anchor";
        anchor.href = "#" + id;
        anchor.textContent = "#";
        anchor.setAttribute("aria-label", "Link to " + headings[h].textContent);
        headings[h].appendChild(anchor);
      }

      // Auto "On this page" Table of Contents for pages with 3+ h2 sections.
      var h2s = main.querySelectorAll("h2[id]");
      var firstH1 = main.querySelector("h1");
      if (h2s.length >= 3 && firstH1) {
        var toc = document.createElement("details");
        toc.className = "toc";
        if (!isMobile) {
          toc.setAttribute("open", "");
        }
        var sum = document.createElement("summary");
        sum.textContent = "On this page";
        toc.appendChild(sum);
        var ul = document.createElement("ul");
        for (var j = 0; j < h2s.length; j++) {
          var li = document.createElement("li");
          var a = document.createElement("a");
          a.href = "#" + h2s[j].getAttribute("id");
          // Strip trailing '#' anchor text we just appended.
          a.textContent = (h2s[j].textContent || "").replace(/\s*#$/, "");
          li.appendChild(a);
          ul.appendChild(li);
        }
        toc.appendChild(ul);
        firstH1.insertAdjacentElement("afterend", toc);
      }

      // Previous / Next navigation derived from the sidebar's Guides + Extensions links.
      var docLinks = [];
      for (var g = 0; g < groups.length; g++) {
        var label = groups[g].querySelector("summary.label");
        var txt = label ? label.textContent.trim() : "";
        if (txt === "Guides" || txt === "Extensions") {
          var gl = groups[g].querySelectorAll("a[href]");
          for (var k = 0; k < gl.length; k++) {
            docLinks.push({ href: gl[k].getAttribute("href"), title: gl[k].textContent.trim() });
          }
        }
      }
      var idx = -1;
      for (var d = 0; d < docLinks.length; d++) {
        if (docLinks[d].href === here) {
          idx = d;
          break;
        }
      }
      if (idx >= 0) {
        var pager = document.createElement("nav");
        pager.className = "doc-pager";
        pager.setAttribute("aria-label", "Page navigation");
        if (idx > 0) {
          var prev = document.createElement("a");
          prev.className = "pager-prev";
          prev.href = docLinks[idx - 1].href;
          prev.innerHTML =
            '<span class="pager-dir">&larr; Previous</span>' +
            '<span class="pager-title"></span>';
          prev.querySelector(".pager-title").textContent = docLinks[idx - 1].title;
          pager.appendChild(prev);
        }
        if (idx + 1 < docLinks.length) {
          var next = document.createElement("a");
          next.className = "pager-next";
          next.href = docLinks[idx + 1].href;
          next.innerHTML =
            '<span class="pager-dir">Next &rarr;</span>' +
            '<span class="pager-title"></span>';
          next.querySelector(".pager-title").textContent = docLinks[idx + 1].title;
          pager.appendChild(next);
        }
        var footer = main.querySelector("footer");
        if (footer) {
          main.insertBefore(pager, footer);
        } else {
          main.appendChild(pager);
        }
      }
    }
  }
})();
