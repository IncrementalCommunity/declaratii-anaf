// easyforme.ro: the portal's menu closes on a click elsewhere, on Escape and when a page is chosen.
(function () {
  "use strict";
  const menu = document.querySelector(".ef-menu");
  if (!menu) return;
  document.addEventListener("click", (e) => { if (menu.open && !menu.contains(e.target)) menu.open = false; });
  document.addEventListener("keydown", (e) => {
    if (e.key === "Escape" && menu.open) { menu.open = false; menu.querySelector("summary").focus(); }
  });
  menu.addEventListener("toggle", () => { if (menu.open) { const a = menu.querySelector("nav a.on") || menu.querySelector("nav a"); a && a.focus(); } });
})();
